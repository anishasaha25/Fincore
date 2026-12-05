# Architecture decision records

Each record covers context, the decision and its consequences. New decisions are appended; superseded ones are marked, not deleted.

---

## ADR-001: Modular monolith, not microservices
**Status:** accepted (B1)

**Context.** There are six domains, one developer, and a hard requirement for ACID money
movement. A transfer touches accounts, ledger, limits, idempotency and audit at once.

**Decision.** One Spring Boot deployable with one package per domain. Each module owns its
tables. Side effects that cross modules go through the outbox and events.

**Consequences.** A transfer is a single local transaction, with no distributed transactions
or sagas on the hot path. A module can be extracted later because its boundaries already
communicate by events. The risk is that boundary discipline depends on convention; Spring
Modulith verification could enforce it later.

## ADR-002: Double-entry ledger with a cached balance
**Status:** accepted (B1)

**Decision.** `ledger_entries` is the source of truth: every money movement writes exactly
one DEBIT and one CREDIT. `accounts.balance` is a cache, updated in the same transaction
and under the same row lock.

**Consequences.** Balance reads are O(1), and the cache can't drift because it only changes
alongside a ledger write. Tests assert `balance == Σ credits − Σ debits`. Deposits come from
a `SYSTEM` cash-clearing account, which is allowed to go negative, so money entering the
system is double-entry too. **Trade-off:** every deposit locks that single system row, a hot
spot. At scale, shard the clearing accounts or drop the cached balance for SYSTEM accounts.

## ADR-003: NUMERIC(19,4) and BigDecimal; reject, never round
**Status:** accepted (B1)

Money is `NUMERIC(19,4)` in PostgreSQL and `BigDecimal` in Java. API amounts are strings
or JSON numbers deserialized directly to `BigDecimal`. An amount with more than two decimal
places is **rejected** (400 or 422), not rounded, because silent rounding is lost money.
The fourth stored decimal is reserved for unit prices in the investments module.

## ADR-004: Pessimistic row locks in ascending ID order
**Status:** accepted (B2)

**Options considered.** Optimistic locking (version column plus retry), SERIALIZABLE
isolation with retry, or pessimistic `SELECT … FOR UPDATE`.

**Decision.** Pessimistic `FOR NO KEY UPDATE` locks at READ COMMITTED, always taken in ascending
account-ID order through a single method (`AccountRepository.lockInOrder`).

**Why.** Transfers on the same account are by definition contended, so optimistic schemes
would just turn contention into retry storms. Fixed lock ordering rules out deadlock cycles
by construction. The 100-transfer test runs A→B and B→A concurrently with zero deadlocks.
Funds and limits are checked **after** the lock, which closes the read-then-write race.

**Bug found by the test, and the fix.** The first version used `FOR UPDATE`, and the
100-transfer test failed with `deadlock detected` despite the ordered locking. The cause:
inserting the `transactions` row runs foreign-key checks that take `FOR KEY SHARE` on
**both** account rows, *before* the ordered lock step. `FOR UPDATE` conflicts with
`KEY SHARE`, so two transfers each waited on the other's FK lock. Since FinCore never
changes account keys, the right strength is `FOR NO KEY UPDATE`, which doesn't conflict with
`KEY SHARE`. The suite then passed in 5 out of 5 repeated runs. Lesson: lock ordering only
prevents deadlocks if *every* lock in the transaction, including implicit FK locks, is
compatible with that order.

## ADR-005: Audit log failure policy is fail-closed
**Status:** accepted (B2)

The audit row is written in the **same transaction** as the change it describes
(`Propagation.MANDATORY`). If the audit insert fails, the money movement rolls back. Audit
rows are append-only, enforced by a trigger. **Trade-off:** the audit table's availability
becomes part of the payment path. That's acceptable because both live in the same database.

## ADR-006: Real PostgreSQL in tests, without Docker
**Status:** accepted (B2)

**Context.** The brief asks for Testcontainers. The development machine has no Docker.

**Decision.** Use `io.zonky.test:embedded-postgres`, which runs real PostgreSQL 16 server
binaries in-process. The concurrency, locking, CHECK and trigger behaviour under test is
PostgreSQL's own, not an emulation like H2.

**Consequences.** `./mvnw verify` works anywhere with a JDK. Switching to Testcontainers
only means replacing `PostgresIntegrationTest`'s datasource. Do that when Docker is
available in CI, if parity with the exact production image matters.

## ADR-007: Idempotency keys scoped per customer, stored with the payment
**Status:** accepted (B2)

The key is `(customer_id, idem_key)` and is stored with a SHA-256 of the canonical request
body, in the same transaction as the transfer. A duplicate in flight blocks on the unique
index rather than racing. Business failures (insufficient funds, limits) are committed as
`FAILED` and their 422 response is stored, so retries are deterministic. Authorization and
validation errors roll back and release the key, because those requests never became payments.
Keys expire after 24 hours (`expires_at`); the cleanup job comes in B3.

## ADR-008: Spring Boot 3.5 rather than 4.x
**Status:** accepted (B1)

Boot 4 (Jackson 3, modularised starters) is available. FinCore pins **3.5.x** because the
libraries in the B3 plan (Spring Kafka, Spring Data Redis, springdoc) and the surrounding
ecosystem are proven on it. Upgrading is a contained change, planned after B6.

## ADR-009: JDBC (JdbcClient), not JPA
**Status:** accepted (B2)

Every statement on the money path is explicit SQL: lock clauses, `ON CONFLICT`,
`RETURNING` and compare-and-set updates. JPA would hide flush ordering and locking behind
the persistence context, which is the wrong trade for a ledger. Reviewers can read the
exact SQL that runs.

## ADR-010: States inside one transaction
**Status:** accepted (B2); revisit in B3

INITIATED → VALIDATED → PROCESSING → SUCCESS currently happen inside one database
transaction. The intermediate states are recorded in `transaction_status_history` with
`clock_timestamp()`, but no other session can observe them. The state machine is still
enforced (compare-and-set on status), and it becomes externally visible once an
asynchronous rail is added. One example would be inter-bank transfers settled by a
consumer.

## ADR-011: One-command local run with embedded PostgreSQL
**Status:** accepted

**Context.** The platform has to be demonstrable on a laptop with no Docker and no database
install.

**Decision.** A `local` Spring profile starts PostgreSQL 16 from the same embedded binaries the
tests use. Its data directory (`backend/.local-pg`) persists between runs. The profile also
seeds a demo dataset through the real services, then backdates the seeded rows so history
screens have depth. `run-local.sh` compiles once and runs the JVM from a private copy of the
classes (`target/run-classes`), so an IDE rebuilding `target/classes` in the background can't
break the running server. The embedded binaries are excluded from the packaged jar.

## ADR-012: Two event transports behind one outbox
**Status:** accepted, supersedes the "relay in B3" note in ADR-010

The relay is the same in both modes and only the `EventPublisher` differs. **kafka**
(production profile) publishes with `acks=all` and an idempotent producer, keyed by account
ID, and the consumer has 3 retries before the dead-letter topic. **inprocess** (local profile)
calls the handlers directly. Handlers are written for at-least-once delivery in both cases:
`processed_events (consumer, event_id)` and `UNIQUE (transaction_id, rule_code)` make a
redelivered event a no-op. `KafkaFlowTest` proves the Kafka path against an in-JVM KRaft
broker, including the dead-letter topic.

## ADR-013: Velocity windows in Redis, with an in-memory twin
**Status:** accepted

A sorted set per account (score = event time, member = event ID) holds the window. Add, trim
and count run as one Lua script, so concurrent consumers see a consistent count, and adding
the same event ID twice is a no-op. Event time comes from the payment, not from processing
time, so a delayed or replayed event is counted in the right window. Local mode uses an
in-memory structure with the same semantics. **Gap:** the Redis implementation runs in the
Docker stack but has no automated test here, because no Redis server is available on this
machine.

## ADR-014: Trades settle through the payment engine
**Status:** accepted

A buy or sell is one transaction covering the order row, the holding update (locked) and a
cash leg posted through `PaymentService.settleTrade` against a SYSTEM brokerage account. So
every rupee spent on shares is a balanced ledger pair, insufficient cash is checked after the
account lock, and the lock order (idempotency key, holding, accounts by ID) can't cycle with
transfers. Cost basis is weighted average (ADR in `PortfolioMath`). Performance history is
rebuilt by replaying fills against daily closes rather than stored, so it can't drift from
the order book.

## ADR-015: Frontend design follows Impeccable "Operate" mode
**Status:** accepted

The product UI is a working tool, so it uses a standard shell (left rail, work areas),
standard controls and one type family (IBM Plex Sans with tabular figures; Plex Mono only for
identifiers). The single signature element is the payment track, which draws the real state
machine. Eyebrow labels, ALL-CAPS labels and card grids are avoided as generic tells. Where
the web-design-guidelines skill asks for Title Case headings, the frontend-design skill's
sentence case wins, recorded in DESIGN.md.

## ADR-016: AI features on a free hosted model, with structural guardrails
**Status:** accepted

**Context.** The platform should show practical AI (an assistant, categorisation, fraud triage)
at no cost, and without a local model, which takes several gigabytes of disk.

**Decision.**
- **Provider.** Any OpenAI-compatible chat API, called with the JDK HTTP client and a strict
  JSON Schema per feature (plain JSON mode for models without schema support).
  The default is Groq's free tier: `openai/gpt-oss-120b` for answers and reviews, and
  `openai/gpt-oss-20b` for categorisation. All of this is configuration, so the provider or
  models can change without code.
- **Spend each request once.** Categories, fraud reviews and the assistant's context snapshot
  are stored in PostgreSQL (`txn_categories`, `ai_fraud_reviews`, `ai_context`). Rules
  categorise everything the ledger decides (trades, deposits, refunds, own-account moves,
  common keywords), and the model sees only the rest, 40 per request. Payment and order events
  mark a customer's snapshot stale; a question rebuilds it only then, or after 15 minutes.
- **Budgets.** `ai_usage` counts requests per subject and day: 25 assistant questions per
  person and 800 requests app-wide by default, under the free tier's limits. When a budget runs
  out the feature says so and the rest of the app is unaffected; categorisation pauses and
  resumes later.
- **Guardrails in code, not only in the prompt.** The model never acts. The assistant may return
  a transfer draft; the server keeps it only if the source is the customer's own active account
  with enough balance and the destination is their other account or a saved beneficiary. The
  customer then confirms it in the normal transfer flow, with its own idempotency key. Fraud
  reviews are advisory, and the decision's audit entry records what the model suggested.
- **Privacy.** Categorisation sends only reference text and amounts. Fraud reviews send facts,
  not names or account numbers. Logs record status codes and token counts, never prompts.

**Consequences.** A free tier can change or slow down without notice; FinCore degrades to rules
and clear messages instead of failing. With no API key, every AI feature switches off.

