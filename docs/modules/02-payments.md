# Module 02: Payment processing
**Status:** Done (B2) · **Package:** `com.fincore.payments`

**Scope.** Transfers between own accounts or to beneficiaries, admin deposits from the SYSTEM
clearing account, admin reversals with compensating entries, and status history.

**State machine.** `INITIATED → VALIDATED → PROCESSING → SUCCESS → REVERSED`; any
pre-terminal state can go to `FAILED` with a `failure_code`.

**Data.** `transactions`, `transaction_status_history`, `ledger_entries`, `idempotency_keys`,
`outbox_events`, `audit_logs`.

**Endpoints.** `POST /api/transfers` (requires `Idempotency-Key`) · `GET /api/transfers` ·
`GET /api/transfers/{id}` · `POST /api/admin/accounts/{id}/deposits` ·
`POST /api/admin/transactions/{id}/reversal`

**Failure codes.** `INSUFFICIENT_FUNDS`, `DAILY_LIMIT_EXCEEDED`, `PER_TRANSACTION_LIMIT`,
`CURRENCY_MISMATCH`, `ACCOUNT_NOT_ACTIVE`. Reversal conflicts: `already-reversed`,
`not-reversible`, `insufficient-funds-for-reversal`.

**Tests.** `TransferConcurrencyTest` (100 parallel, overdraft race, daily-limit race, global
balance invariant), `IdempotencyTest` (20 concurrent same-key, body mismatch, failure
replay, per-customer scope), `ReversalTest` (compensation, concurrent double reversal,
insufficient funds, append-only triggers, CHECK constraint), `PaymentStatusTest`.
