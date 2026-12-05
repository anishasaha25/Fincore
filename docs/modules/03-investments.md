# Module 03: Investment portfolio
**Status:** Done · **Schema:** present (`V2__investments_fraud_recon.sql`)

**Scope.** A simulated price feed writes `price_ticks` and updates `instruments.last_price`.
Market BUY and SELL orders fill at the last price and are paid from a linked cash account
through the payment engine, so they're double-entry. Holdings use weighted-average cost.
The module reports realized and unrealized P&L, allocation, and daily `portfolio_snapshots`.

**Cost basis.** On BUY: `avg = (q·avg + q_b·p_b) / (q + q_b)`. On SELL:
`realized += q_s · (p_s − avg)`, and avg is unchanged. Unrealized P&L is `q · (last − avg)`.
Quantities are `NUMERIC(19,6)`. Rounding is half-even, only at presentation.

**Planned tests.** Hand-calculated cases (partial sells, sell-all then rebuy, fractional
quantities), a short-selling rejection, and concurrent orders on one holding.
