# Module 04: Fraud detection
**Status:** Done · **Schema:** present (`fraud_rules` seeded, `fraud_flags`, `processed_events`)

**Scope.** An outbox relay publishes to `payments.events`, keyed by account ID. An idempotent
consumer (`processed_events` primary key, plus a `UNIQUE (transaction_id, rule_code)` on flags)
evaluates the rules held in the database:

| Rule | Params (seeded) | Mechanism |
|---|---|---|
| `AMOUNT_THRESHOLD` | amount 2,00,000 | compare |
| `VELOCITY` | 5 in 60 s | Redis `ZADD` / `ZREMRANGEBYSCORE` / `ZCARD` per account |
| `NEW_BENE_LARGE` | ≥ 50,000 within 24 h of adding | join `beneficiaries.created_at` |
| `UNUSUAL_HOUR` | 01:00 to 05:00 Asia/Kolkata | zoned clock |

Flags move `OPEN → IN_REVIEW → CLEARED | CONFIRMED`. Each admin decision is audited.
Retries use exponential backoff and then go to `payments.events.DLT`. A correlation ID is
carried in the message headers.

**Planned tests.** An end-to-end path (transfer → event → flag → review queue), a redelivered
event producing no duplicate flag, a DLT after poison messages, and window-boundary cases for velocity.
