# FinCore: Digital Banking and Investment Operations Platform

A full-stack platform for digital banking, fund transfers, transaction monitoring and investment
portfolio management. It runs on a double-entry ledger in PostgreSQL, with Kafka event processing,
fraud screening and bank-statement reconciliation.

**Stack:** Java 25 · Spring Boot 3.5 · Spring Security (JWT) · PostgreSQL 16 · Kafka · Redis · React + TypeScript · Docker

## Run it

**New computer?** Follow [SETUP.md](SETUP.md): step-by-step instructions for macOS, Linux, Windows and
Docker, with troubleshooting. The short version:

```bash
git clone https://github.com/anishasaha25/Fincore.git && cd Fincore
```

### On a laptop, no Docker needed
```bash
brew install openjdk@25        # once
./run-local.sh                 # API on :8080, web app opens on http://localhost:5173
```
The first start downloads dependencies, starts its own PostgreSQL 16 and seeds four months of
demo data. Sign in with one click on the login page:

| Profile | Email | Try this |
|---|---|---|
| Customer (Anisha Saha) | `anisha@fincore.local` | Send money, retry the same request, buy and sell shares, open an account |
| Customer (Biswanath Saha) | `biswanath@fincore.local` | Has a refund request waiting for an admin |
| Admin (Manasi Saha) | `admin@fincore.local` | Review fraud flags, approve the refund, reconcile a statement, suspend a customer |
| Auditor (Sattwik Sarkar) | `auditor@fincore.local` | Same console, read only, plus the audit log |

The password for all of them is `FinCore-Demo-2026` (local database only). Run `./run-local.sh reset`
to wipe the local database, and the demo data is re-seeded on the next start.

### Turn on the AI features (optional, free)
FinCore runs without AI. To switch it on, create a free key at [console.groq.com/keys](https://console.groq.com/keys),
then put it in a git-ignored `.env` and restart:
```bash
echo 'GROQ_API_KEY=your-key' >> .env
./run-local.sh
```
That adds **Ask FinCore** (⌘K), spending categories on Home, and an AI second opinion on fraud flags.
Groq's free tier has daily limits, so FinCore keeps its own budget (25 questions per person per day,
800 requests in total by default) and stores every result instead of asking twice.

### Full stack with Kafka and Redis (Docker)
```bash
cp .env.example .env           # set FINCORE_DB_PASSWORD and FINCORE_JWT_SECRET (openssl rand -base64 48)
docker compose up --build      # web on http://localhost:8081, API on :8080
```
The API runs with the `kafka` profile here: events go through Kafka and velocity windows live in Redis.

### Tests
```bash
cd backend && ./mvnw verify    # 64 tests on real PostgreSQL 16 and an in-JVM Kafka broker
```

## What's built

| Module | Features |
|---|---|
| **Customer banking** | Registration and login, multiple savings and current accounts, balances, ledger history with keyset pagination, transfers, beneficiaries, daily and per-transfer limits |
| **Investments** | Simulated live prices, buy and sell orders, weighted-average cost, realized and unrealized P&L, sector allocation, 30/90/180-day performance against invested cost |
| **Payment processing** | Idempotent initiation, validation, the state machine `INITIATED → VALIDATED → PROCESSING → SUCCESS/FAILED → REVERSED` with timestamps, failure reasons, a customer refund request leading to admin approval and a compensating reversal |
| **Fraud detection** | Rules held in the database (amount threshold, velocity window, large transfer to a new beneficiary, unusual hour), editable thresholds, flags raised after settlement, admin review queue (assign, clear, confirm, reverse) |
| **Reconciliation** | CSV statement upload; exact then fuzzy matching; duplicates, unmatched rows and ledger entries missing from the statement; CSV report export; a sample statement generator for demos |
| **AI (optional)** | **Ask FinCore**: an assistant that answers from a stored snapshot of the customer's own data and can draft (never send) a transfer. **Spending categories**: rules first, then batched model calls for free-text references, stored once. **Fraud second opinion**: a model reviews anonymised facts about a flag and suggests clear, confirm or review; the admin decides and the audit log records both |
| **Admin and audit** | Operations overview, transaction monitor with filters, customer management (deposit, suspend, restore), roles CUSTOMER/ADMIN/AUDITOR, and an append-only audit log with before and after state |

## Where each resume claim lives

| Claim | Implementation | Proof |
|---|---|---|
| **ACID payments** | `PaymentService`: one transaction posts a balanced DEBIT/CREDIT pair, the cached balance, an outbox event and an audit row | `ledgerIsBalancedGlobally`, `ReversalTest` |
| **Idempotency** | `IdempotencyStore`: key plus body hash stored with the payment; duplicates wait on the unique index, then replay the stored response | 20 concurrent same-key requests produce 1 transaction (`IdempotencyTest`), and the UI shows a replay |
| **Concurrency control** | `SELECT … FOR NO KEY UPDATE` in ascending account-ID order; funds and limits checked after the lock | 100 parallel transfers with no deadlocks; overdraft and daily-limit races (`TransferConcurrencyTest`); no oversell (`TradeFlowTest`) |
| **Kafka async processing** | Transactional outbox, then `OutboxRelay` (`SKIP LOCKED`), then `payments.events` keyed by account, then a listener with retries and a DLT | `KafkaFlowTest` against an embedded KRaft broker, including poison message to DLT |
| **Reconciliation** | `Matcher` (pure) plus `ReconService` (batch inserts, timing) | 9,045-row statement reconciled in about 150 ms (`ReconIntegrationTest`) |
| **Suspicious-activity monitoring** | `FraudEngine` (idempotent consumer), Redis Lua sliding window, review API | `FraudFlowTest`: each rule, configurable threshold, redelivery is a no-op |
| **Optimized SQL** | Partial covering index for daily limits, keyset pagination indexes, `SKIP LOCKED` queue index, set-based report queries | See *Indexes worth noting* in [docs/architecture.md](docs/architecture.md) |
| **AI with guardrails** | `com.fincore.ai`: OpenAI-compatible client (Groq), per-person and app-wide daily budgets, server-side checks on every model-proposed transfer, results stored in PostgreSQL | `AiFeaturesTest` (scripted model): drafts to non-beneficiaries or over the balance are dropped, quotas enforced, fraud-review prompts carry no names or account numbers |
| **Secure REST APIs** | Spring Security resource server (HS256 JWT), rotating refresh tokens with reuse detection, lockout, object-level 404s, RFC 9457 errors, PII-masked logs | `ApiSecurityTest`, `RefundAndRbacTest` |

## Repository map
```
backend/     Spring Boot modular monolith: identity, banking, payments, events, fraud, recon, invest, admin
frontend/    React + TypeScript product UI (customer app and operations console)
docs/        architecture.md, decisions.md (ADRs 001–016), modules/, test-evidence.md
DESIGN.md    Product UI design system (Impeccable "Operate" mode)
run-local.sh One-command local run
```

## Design decisions and trade-offs
The full record is in [docs/decisions.md](docs/decisions.md). The short version:
- **Pessimistic, ordered row locks** instead of optimistic retries. Plain `FOR UPDATE` deadlocked
  against foreign-key locks under test; `FOR NO KEY UPDATE` fixed it (ADR-004).
- **Cached balance plus append-only ledger**, both written under the same lock. The cost is that
  SYSTEM clearing and brokerage accounts become hot rows.
- **Fail-closed audit**: no audit row means no money movement.
- **Plain SQL (`JdbcClient`) over JPA** on the money path, so every lock is visible.
- **One outbox, two transports**: Kafka in production, in-process for the laptop demo.
- **Known gap:** the Redis velocity store runs in the Docker stack but has no automated test here
  (ADR-013).
