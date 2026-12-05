-- FinCore core schema: identity, accounts, double-entry ledger, payments, idempotency,
-- outbox and audit. Money is NUMERIC(19,4); never floating point.

-- ---------------------------------------------------------------- identity
CREATE TABLE customers (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email           VARCHAR(254) NOT NULL,
    password_hash   VARCHAR(100) NOT NULL,
    full_name       VARCHAR(120) NOT NULL,
    role            VARCHAR(16)  NOT NULL DEFAULT 'CUSTOMER'
                    CHECK (role IN ('CUSTOMER', 'ADMIN', 'AUDITOR', 'SYSTEM')),
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE'
                    CHECK (status IN ('ACTIVE', 'SUSPENDED', 'CLOSED')),
    failed_logins   INT          NOT NULL DEFAULT 0 CHECK (failed_logins >= 0),
    locked_until    TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
-- Case-insensitive uniqueness without a citext dependency.
CREATE UNIQUE INDEX ux_customers_email ON customers (lower(email));

CREATE TABLE refresh_tokens (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id  BIGINT      NOT NULL REFERENCES customers (id),
    token_hash   CHAR(64)    NOT NULL UNIQUE,      -- SHA-256 hex; the raw token is never stored
    expires_at   TIMESTAMPTZ NOT NULL,
    revoked_at   TIMESTAMPTZ,
    replaced_by  BIGINT REFERENCES refresh_tokens (id),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_refresh_tokens_customer ON refresh_tokens (customer_id) WHERE revoked_at IS NULL;

-- ---------------------------------------------------------------- accounts
-- Account numbers come from a sequence: no collision retries inside a transaction
-- (a failed INSERT aborts the whole Postgres transaction).
CREATE SEQUENCE account_number_seq START WITH 4000000001 MAXVALUE 9999999999;

CREATE TABLE accounts (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id  BIGINT        NOT NULL REFERENCES customers (id),
    number       VARCHAR(20)   NOT NULL UNIQUE,
    kind         VARCHAR(16)   NOT NULL CHECK (kind IN ('SAVINGS', 'CURRENT', 'SYSTEM')),
    currency     CHAR(3)       NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$'),
    balance      NUMERIC(19,4) NOT NULL DEFAULT 0,
    status       VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'FROZEN', 'CLOSED')),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    -- Customer accounts can never go negative. SYSTEM accounts (cash-in clearing) may.
    CONSTRAINT ck_accounts_non_negative CHECK (kind = 'SYSTEM' OR balance >= 0)
);
CREATE INDEX ix_accounts_customer ON accounts (customer_id);

CREATE TABLE account_limits (
    account_id       BIGINT PRIMARY KEY REFERENCES accounts (id),
    daily_limit      NUMERIC(19,4) NOT NULL CHECK (daily_limit > 0),
    per_txn_limit    NUMERIC(19,4) NOT NULL CHECK (per_txn_limit > 0),
    updated_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_limits_order CHECK (per_txn_limit <= daily_limit)
);

CREATE TABLE beneficiaries (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id  BIGINT      NOT NULL REFERENCES customers (id),
    account_id   BIGINT      NOT NULL REFERENCES accounts (id),
    nickname     VARCHAR(60) NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ux_beneficiary UNIQUE (customer_id, account_id)
);

-- ---------------------------------------------------------------- payments
CREATE TABLE transactions (
    id                 UUID          PRIMARY KEY,
    public_ref         VARCHAR(16)   NOT NULL UNIQUE,
    kind               VARCHAR(16)   NOT NULL CHECK (kind IN ('TRANSFER', 'DEPOSIT', 'REVERSAL')),
    initiated_by       BIGINT        NOT NULL REFERENCES customers (id),
    source_account_id  BIGINT        NOT NULL REFERENCES accounts (id),
    dest_account_id    BIGINT        NOT NULL REFERENCES accounts (id),
    amount             NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    currency           CHAR(3)       NOT NULL,
    reference          VARCHAR(140),
    status             VARCHAR(16)   NOT NULL
                       CHECK (status IN ('INITIATED', 'VALIDATED', 'PROCESSING', 'SUCCESS', 'FAILED', 'REVERSED')),
    failure_code       VARCHAR(40),
    reverses_id        UUID REFERENCES transactions (id),
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_txn_distinct_accounts CHECK (source_account_id <> dest_account_id),
    CONSTRAINT ck_txn_failure_code CHECK ((status = 'FAILED') = (failure_code IS NOT NULL))
);
-- History per account, newest first.
CREATE INDEX ix_txn_source_created ON transactions (source_account_id, created_at DESC);
CREATE INDEX ix_txn_dest_created   ON transactions (dest_account_id, created_at DESC);
-- Daily-limit lookups only ever sum settled outgoing transfers.
CREATE INDEX ix_txn_limit_window ON transactions (source_account_id, created_at)
    INCLUDE (amount) WHERE status = 'SUCCESS' AND kind = 'TRANSFER';
-- A transaction can be reversed at most once.
CREATE UNIQUE INDEX ux_txn_reverses_once ON transactions (reverses_id) WHERE reverses_id IS NOT NULL;

CREATE TABLE transaction_status_history (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_id  UUID        NOT NULL REFERENCES transactions (id),
    from_status     VARCHAR(16),
    to_status       VARCHAR(16) NOT NULL,
    note            VARCHAR(200),
    at              TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_txn_history ON transaction_status_history (transaction_id, id);

-- ---------------------------------------------------------------- ledger
CREATE TABLE ledger_entries (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_id  UUID          NOT NULL REFERENCES transactions (id),
    account_id      BIGINT        NOT NULL REFERENCES accounts (id),
    direction       VARCHAR(6)    NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount          NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    balance_after   NUMERIC(19,4) NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now()
);
-- Keyset pagination of account history: WHERE account_id = ? AND id < ? ORDER BY id DESC.
CREATE INDEX ix_ledger_account_id ON ledger_entries (account_id, id DESC);
CREATE INDEX ix_ledger_txn ON ledger_entries (transaction_id);

-- ---------------------------------------------------------------- idempotency
CREATE TABLE idempotency_keys (
    customer_id     BIGINT      NOT NULL REFERENCES customers (id),
    idem_key        VARCHAR(64) NOT NULL,
    request_hash    CHAR(64)    NOT NULL,
    transaction_id  UUID REFERENCES transactions (id),
    response_status INT,
    response_body   TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ NOT NULL DEFAULT now() + interval '24 hours',
    PRIMARY KEY (customer_id, idem_key)
);
CREATE INDEX ix_idem_expires ON idempotency_keys (expires_at);

-- ---------------------------------------------------------------- outbox
CREATE TABLE outbox_events (
    id             UUID         PRIMARY KEY,
    aggregate_type VARCHAR(40)  NOT NULL,
    aggregate_id   VARCHAR(64)  NOT NULL,   -- Kafka message key (account id), preserves per-account order
    event_type     VARCHAR(60)  NOT NULL,
    payload        JSONB        NOT NULL,
    correlation_id VARCHAR(64),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at   TIMESTAMPTZ,
    attempts       INT          NOT NULL DEFAULT 0
);
-- The relay only ever scans unpublished rows in insertion order.
CREATE INDEX ix_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;

-- ---------------------------------------------------------------- audit
CREATE TABLE audit_logs (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor_id       BIGINT,
    actor_role     VARCHAR(16),
    action         VARCHAR(60)  NOT NULL,
    entity_type    VARCHAR(40)  NOT NULL,
    entity_id      VARCHAR(64)  NOT NULL,
    before_state   JSONB,
    after_state    JSONB,
    correlation_id VARCHAR(64),
    ip_address     VARCHAR(45),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_audit_entity ON audit_logs (entity_type, entity_id, id DESC);
CREATE INDEX ix_audit_actor  ON audit_logs (actor_id, id DESC);

-- ---------------------------------------------------------------- append-only enforcement
-- Ledger entries and audit rows are immutable. Corrections are new rows (reversals),
-- never edits. Enforced in the database so no application bug can bypass it.
CREATE FUNCTION forbid_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only (% rejected)', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'restrict_violation';
END $$;

CREATE TRIGGER trg_ledger_immutable BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER trg_audit_immutable BEFORE UPDATE OR DELETE ON audit_logs
    FOR EACH ROW EXECUTE FUNCTION forbid_mutation();

-- ---------------------------------------------------------------- system bootstrap
-- The SYSTEM principal owns the cash-in clearing account that funds deposits, so every
-- rupee that enters a customer account has a matching debit somewhere.
INSERT INTO customers (email, password_hash, full_name, role)
VALUES ('system@fincore.internal', '!disabled', 'FinCore System', 'SYSTEM');

INSERT INTO accounts (customer_id, number, kind, currency)
SELECT id, 'SYS-CASH-INR', 'SYSTEM', 'INR' FROM customers WHERE role = 'SYSTEM';
