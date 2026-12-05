# Architecture

FinCore is a **modular monolith**: one deployable Spring Boot application, split into
packages that each own their tables. Modules don't read each other's tables for side
effects. Those go through the transactional outbox and, from Phase B3, Kafka.

```
com.fincore
├── common      errors (RFC 9457), correlation ids, audit log, outbox writer, PII masking
├── identity    registration, login, JWT, refresh rotation, lockout, RBAC
├── banking     accounts, limits, beneficiaries, ledger history
├── payments    transfers, deposits, reversals, idempotency, state machine
├── events      outbox relay, Kafka publisher/consumer + DLT, in-process dispatcher
├── fraud       rule engine (DB-configured), Redis/in-memory velocity windows, review API
├── recon       CSV parser, exact → fuzzy matcher, reports, sample statements
├── invest      simulated market and price feed, orders, weighted-average P&L, performance
├── admin       operations overview, transaction monitor, customers, refund workflow
└── local       local profile only: embedded PostgreSQL and the demo data seeder
```

## Request flow: transfer

```mermaid
flowchart LR
    C[Client<br/>Idempotency-Key] -->|POST /api/transfers| A[API<br/>JWT + RBAC]
    A --> P[Payment engine]
    subgraph TX [one PostgreSQL transaction]
      P --> K[(idempotency_keys<br/>claim)]
      P --> L[(accounts<br/>FOR UPDATE, id order)]
      P --> E[(ledger_entries<br/>DEBIT + CREDIT)]
      P --> O[(outbox_events)]
      P --> U[(audit_logs)]
    end
    O -.->|B3: relay, SKIP LOCKED| KF[[Kafka<br/>payments.events<br/>key = accountId]]
    KF -.-> F[Fraud consumer] -.-> R[(Redis ZSET<br/>velocity window)]
    F -.-> Q[Admin review queue]
    KF -.-> AU[Audit / notifications]
```

Solid lines are synchronous and inside the request. Dashed lines are asynchronous with
at-least-once delivery. The relay (`OutboxRelay`) claims rows with `FOR UPDATE SKIP LOCKED`
and hands them to an `EventPublisher`. In the `kafka` profile that publisher is Kafka
(topic `payments.events`, keyed by account, with retries and then `payments.events.DLT`). In
the `local` profile it dispatches in-process to the same handlers, so the app runs without
a broker (ADR-012). Handlers are idempotent through `processed_events`.

## Transfer algorithm

All of this runs inside one `@Transactional` method, `PaymentService.transfer`, at READ COMMITTED:

1. **Claim the key.** `INSERT INTO idempotency_keys … ON CONFLICT DO NOTHING`. A concurrent
   duplicate blocks on the unique index until the first request commits, then reads the
   stored response. If the stored body hash differs, the request gets 422 `idempotency-key-reused`.
2. **Authorize.** The source account must belong to the caller. The destination must be one
   of the caller's own accounts or a registered beneficiary. Failing either check returns
   404 or 422 and rolls back, which releases the key.
3. **Record intent.** Insert the `transactions` row as `INITIATED`, then run the static
   checks (status, currency, per-transaction limit) and move it to `VALIDATED`.
4. **Lock.** `SELECT … FROM accounts WHERE id IN (a, b) ORDER BY id FOR NO KEY UPDATE`. The same
   ascending order is used everywhere, so lock cycles (deadlocks) cannot form. `NO KEY` matters:
   plain `FOR UPDATE` conflicts with the `KEY SHARE` locks taken by FK checks in step 3, and
   that deadlocked under test (ADR-004). Move to `PROCESSING`.
5. **Re-check under the lock.** Check the daily limit (sum of today's settled transfers)
   and the balance. A failure here is committed as `FAILED` with a code, and that response
   is stored for replay.
6. **Post.** One DEBIT and one CREDIT ledger row with the resulting balances, plus an
   update to the cached `accounts.balance`. `CHECK (balance >= 0)` backs this up.
7. **Emit and audit.** Write an outbox event keyed by account ID and an audit row. Store the
   201 response on the idempotency key, then commit.

## Data model

```mermaid
erDiagram
    customers ||--o{ accounts : owns
    customers ||--o{ beneficiaries : registers
    customers ||--o{ refresh_tokens : has
    accounts ||--o| account_limits : "limited by"
    accounts ||--o{ ledger_entries : posts
    transactions ||--|{ ledger_entries : "balanced by (2)"
    transactions ||--o{ transaction_status_history : "moves through"
    transactions |o--o| transactions : "reverses"
    customers ||--o{ idempotency_keys : sends
    transactions ||--o{ fraud_flags : "flagged by"
    fraud_rules ||--o{ fraud_flags : raises
    accounts ||--o{ recon_runs : "reconciled in"
    recon_runs ||--|{ recon_lines : contains
    customers ||--o{ orders : places
    customers ||--o{ holdings : holds
    instruments ||--o{ orders : "traded in"
```

### Invariants and where they are enforced

| Invariant | Enforcement |
|---|---|
| Customer balance never negative | `ck_accounts_non_negative` CHECK, plus a check after the row lock |
| Every transaction balances | Code posts pairs. Test `ledgerIsBalancedGlobally` checks every transaction in the DB |
| Ledger and audit are immutable | `forbid_mutation()` trigger on UPDATE/DELETE |
| A payment is reversed at most once | Row lock on the original, plus the `ux_txn_reverses_once` unique partial index |
| A FAILED payment carries a reason | `ck_txn_failure_code` CHECK |
| Legal state transitions only | `PaymentStatus.canMoveTo`, plus a compare-and-set `UPDATE … WHERE status = :from` |
| One outcome per idempotency key | Primary key `(customer_id, idem_key)` in the same transaction as the money movement |

### Indexes worth noting

- `ix_ledger_account_id (account_id, id DESC)`: keyset pagination of history. Each page
  costs the same no matter how deep the history goes; there's no `OFFSET`.
- `ix_txn_limit_window … INCLUDE (amount) WHERE status = 'SUCCESS' AND kind = 'TRANSFER'`:
  the daily-limit sum is an index-only scan over a partial index.
- `ix_outbox_unpublished (created_at) WHERE published_at IS NULL`: the relay scans only
  pending rows, so the index stays small as history grows.

## Security model

- **Authentication.** HS256 JWT access tokens (15 min) issued by `NimbusJwtEncoder` and
  validated by Spring's resource server. Refresh tokens are opaque random values, stored as
  SHA-256 hashes and rotated on every use. Presenting a rotated token revokes the whole family.
- **Lockout.** After 5 failures the account locks for 15 minutes. The failure counter
  commits even though the request fails, and unknown e-mails spend the same bcrypt time.
- **Authorization.** URL rules for roles (`/api/admin/**` is ADMIN only, with audit logs
  readable by ADMIN or AUDITOR). Object-level checks in services return **404** rather than
  403, so account IDs can't be enumerated.
- **Errors.** RFC 9457 `application/problem+json` with a stable `type` URI and the
  correlation ID. No stack traces or SQL leave the server.
- **Logs.** A Logback converter masks e-mails and digit runs of 10 or more.
- **Secrets.** There are none in the repository. The app refuses to start without a JWT
  secret of at least 32 bytes.
