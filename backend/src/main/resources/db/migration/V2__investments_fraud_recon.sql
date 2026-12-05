-- Schema for modules built in later phases (B3: fraud, reconciliation; B4: investments).
-- Created now so the full data model is reviewable and foreign keys are fixed early.

-- ---------------------------------------------------------------- investments
CREATE TABLE instruments (
    symbol      VARCHAR(16)  PRIMARY KEY,
    name        VARCHAR(120) NOT NULL,
    currency    CHAR(3)      NOT NULL DEFAULT 'INR',
    last_price  NUMERIC(19,4) NOT NULL CHECK (last_price > 0),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE price_ticks (
    symbol  VARCHAR(16)   NOT NULL REFERENCES instruments (symbol),
    at      TIMESTAMPTZ   NOT NULL,
    price   NUMERIC(19,4) NOT NULL CHECK (price > 0),
    PRIMARY KEY (symbol, at)
);

CREATE TABLE orders (
    id            UUID          PRIMARY KEY,
    customer_id   BIGINT        NOT NULL REFERENCES customers (id),
    account_id    BIGINT        NOT NULL REFERENCES accounts (id),
    symbol        VARCHAR(16)   NOT NULL REFERENCES instruments (symbol),
    side          VARCHAR(4)    NOT NULL CHECK (side IN ('BUY', 'SELL')),
    quantity      NUMERIC(19,6) NOT NULL CHECK (quantity > 0),
    fill_price    NUMERIC(19,4),
    status        VARCHAR(16)   NOT NULL CHECK (status IN ('NEW', 'FILLED', 'REJECTED')),
    reject_code   VARCHAR(40),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX ix_orders_customer ON orders (customer_id, created_at DESC);

CREATE TABLE holdings (
    customer_id   BIGINT        NOT NULL REFERENCES customers (id),
    symbol        VARCHAR(16)   NOT NULL REFERENCES instruments (symbol),
    quantity      NUMERIC(19,6) NOT NULL CHECK (quantity >= 0),
    avg_cost      NUMERIC(19,6) NOT NULL CHECK (avg_cost >= 0),
    realized_pnl  NUMERIC(19,4) NOT NULL DEFAULT 0,
    updated_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    PRIMARY KEY (customer_id, symbol)
);

CREATE TABLE portfolio_snapshots (
    customer_id   BIGINT        NOT NULL REFERENCES customers (id),
    as_of         DATE          NOT NULL,
    market_value  NUMERIC(19,4) NOT NULL,
    cost_basis    NUMERIC(19,4) NOT NULL,
    PRIMARY KEY (customer_id, as_of)
);

-- ---------------------------------------------------------------- fraud
CREATE TABLE fraud_rules (
    code        VARCHAR(40)  PRIMARY KEY,
    description VARCHAR(200) NOT NULL,
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    params      JSONB        NOT NULL,
    severity    VARCHAR(8)   NOT NULL CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH')),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

INSERT INTO fraud_rules (code, description, params, severity) VALUES
  ('AMOUNT_THRESHOLD', 'Single transfer above a fixed amount',            '{"amount": "200000.00"}',                 'MEDIUM'),
  ('VELOCITY',         'Too many outgoing transfers in a sliding window', '{"count": 5, "windowSeconds": 60}',       'HIGH'),
  ('NEW_BENE_LARGE',   'Large transfer to a beneficiary added recently',  '{"amount": "50000.00", "withinHours": 24}', 'HIGH'),
  ('UNUSUAL_HOUR',     'Transfer during low-activity hours (local time)', '{"fromHour": 1, "toHour": 5, "zone": "Asia/Kolkata"}', 'LOW');

CREATE TABLE fraud_flags (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_id  UUID        NOT NULL REFERENCES transactions (id),
    rule_code       VARCHAR(40) NOT NULL REFERENCES fraud_rules (code),
    detail          JSONB       NOT NULL,
    status          VARCHAR(16) NOT NULL DEFAULT 'OPEN'
                    CHECK (status IN ('OPEN', 'IN_REVIEW', 'CLEARED', 'CONFIRMED')),
    reviewed_by     BIGINT REFERENCES customers (id),
    reviewed_at     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ux_flag_once UNIQUE (transaction_id, rule_code)   -- idempotent consumer
);
CREATE INDEX ix_flags_queue ON fraud_flags (status, created_at) WHERE status IN ('OPEN', 'IN_REVIEW');

CREATE TABLE processed_events (
    consumer   VARCHAR(40) NOT NULL,
    event_id   UUID        NOT NULL,
    at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);

-- ---------------------------------------------------------------- reconciliation
CREATE TABLE recon_runs (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id    BIGINT       NOT NULL REFERENCES accounts (id),
    file_name     VARCHAR(200) NOT NULL,
    file_sha256   CHAR(64)     NOT NULL,
    row_count     INT          NOT NULL DEFAULT 0,
    matched_exact INT          NOT NULL DEFAULT 0,
    matched_fuzzy INT          NOT NULL DEFAULT 0,
    unmatched     INT          NOT NULL DEFAULT 0,
    duplicates    INT          NOT NULL DEFAULT 0,
    duration_ms   BIGINT,
    started_by    BIGINT       NOT NULL REFERENCES customers (id),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE recon_lines (
    run_id          BIGINT        NOT NULL REFERENCES recon_runs (id),
    line_no         INT           NOT NULL,
    value_date      DATE          NOT NULL,
    amount          NUMERIC(19,4) NOT NULL,
    reference       VARCHAR(140),
    outcome         VARCHAR(16)   NOT NULL CHECK (outcome IN ('EXACT', 'FUZZY', 'UNMATCHED', 'DUPLICATE')),
    transaction_id  UUID REFERENCES transactions (id),
    PRIMARY KEY (run_id, line_no)
);
