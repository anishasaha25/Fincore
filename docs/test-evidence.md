# Test evidence

Recorded 2026-11-29 on Apple Silicon, JDK 21.0.13 (Homebrew), embedded PostgreSQL 16.16 and an
in-JVM Kafka KRaft broker. Command: `cd backend && ./mvnw -B verify`.

| Suite | Tests | Covers |
|---|---|---|
| TransferConcurrencyTest | 4 | 100 parallel transfers, overdraft race, daily-limit race, global ledger balance |
| IdempotencyTest | 4 | 20 concurrent same-key requests, key reuse with a different body, failure replay, per-customer scope |
| ReversalTest | 5 | compensating entries, concurrent double reversal, insufficient funds, append-only triggers, CHECK constraint |
| ApiSecurityTest | 7 | 401 problem+json, object-level 404, RBAC, transfer over HTTP with replay header, sub-paise rejection, lockout, refresh rotation |
| RefundAndRbacTest | 3 | dispute, approval and reversal; auditor is read-only; suspended customer can't transfer |
| FraudFlowTest | 4 | new-beneficiary-large, velocity window, DB-configurable threshold, idempotent redelivery |
| KafkaFlowTest | 2 | transfer → outbox → Kafka → consumer → flag; poison message → DLT |
| ReconIntegrationTest | 2 | 9,045-row statement with every outcome; duplicate detection |
| MatcherTest | 4 | exact/duplicate/fuzzy/ambiguous outcomes; CSV parsing and line-numbered errors |
| PortfolioMathTest | 7 | hand-calculated weighted average, partial sell, loss, flat-then-rebuy, unrealized, rounding, no shorting |
| TradeFlowTest | 4 | buy/sell through the ledger, 10 concurrent sells (no oversell), idempotent order, performance replay |
| PaymentStatusTest, MoneyAndMaskingTest | 5 | state machine transitions; money scale; PII masking |
| **Total** | **51** | **0 failures, 0 errors** |

```
[evidence] 100 parallel transfers: 100 succeeded, 0 rejected, 145 ms
[evidence] 20 concurrent same-key requests -> 1 transaction, 19 replays
[evidence] reconciliation of 9045 rows: exact=7714 fuzzy=1286 duplicates=20 unmatched=25 missing=800 in 155 ms
[evidence] Kafka path: transfer -> outbox -> payments.events -> fraud flag OK
```

## UI verification
A Playwright run against the live local stack (Chrome) does the following:
- signs in as a customer, sends a transfer through the confirmation dialog, and retries it with
  the same key (the UI reports "already processed… nothing was sent twice")
- opens payments, account history, the trading desk and orders
- signs in as admin and opens the overview, fraud queue, rules, transaction monitor, customers,
  refunds, audit log and reconciliation (downloads a sample statement and uploads it)

The run finishes with zero console errors and zero 5xx responses. All 13 screens have no
horizontal overflow at 390px and 768px. Clickable rows open with the keyboard (Tab, then Enter),
and the first Tab reaches "Skip to content".

## Defects the tests caught during development
1. `FOR UPDATE` deadlocked against foreign-key `KEY SHARE` locks; fixed with `FOR NO KEY UPDATE` (ADR-004).
2. A text block stripped the trailing space before `RETURNING`, producing invalid SQL.
3. `appendOnly` passed vacuously on an empty table; it now creates its own rows first.
4. The performance query used an untyped `? - interval` parameter (500 in the UI); fixed and tested.
5. The demo seed screened history at real time, which produced false "unusual hour" and velocity flags; the relay is now paused during seeding.
