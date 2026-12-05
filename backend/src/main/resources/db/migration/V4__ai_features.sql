-- AI features (ADR-016). Everything a model produces is stored, so it is computed once,
-- survives restarts, and costs no further API calls to show again.

-- One category per settled transaction. RULE rows come from deterministic rules,
-- AI rows from the language model, USER rows from a customer correcting either.
CREATE TABLE txn_categories (
    transaction_id  UUID         PRIMARY KEY REFERENCES transactions (id),
    category        VARCHAR(32)  NOT NULL,
    source          VARCHAR(8)   NOT NULL CHECK (source IN ('RULE', 'AI', 'USER')),
    model           VARCHAR(80),
    categorized_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_ai_has_model CHECK ((source = 'AI') = (model IS NOT NULL))
);
CREATE INDEX ix_txn_categories_category ON txn_categories (category);

-- A model's reading of a fraud flag. A suggestion only: the admin's decision stays in fraud_flags.
CREATE TABLE ai_fraud_reviews (
    flag_id         BIGINT       PRIMARY KEY REFERENCES fraud_flags (id),
    summary         TEXT         NOT NULL,
    recommendation  VARCHAR(8)   NOT NULL CHECK (recommendation IN ('CLEAR', 'CONFIRM', 'REVIEW')),
    confidence      VARCHAR(8)   NOT NULL CHECK (confidence IN ('LOW', 'MEDIUM', 'HIGH')),
    reasons         JSONB        NOT NULL,
    model           VARCHAR(80)  NOT NULL,
    requested_by    BIGINT       NOT NULL REFERENCES customers (id),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- The assistant's context: a compact snapshot of one customer's money, rebuilt only when a
-- payment or order touches their accounts (payment and order events mark it stale).
CREATE TABLE ai_context (
    customer_id  BIGINT       PRIMARY KEY REFERENCES customers (id),
    snapshot     JSONB        NOT NULL,
    stale        BOOLEAN      NOT NULL DEFAULT false,
    built_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Daily request and token counts, per subject ("customer:42", "system") and feature, so the
-- app stays inside the provider's free quota and each person gets a fair share of it.
CREATE TABLE ai_usage (
    subject            VARCHAR(40)  NOT NULL,
    day                DATE         NOT NULL,
    feature            VARCHAR(16)  NOT NULL CHECK (feature IN ('ASSISTANT', 'CATEGORIZE', 'FRAUD_REVIEW')),
    requests           INT          NOT NULL DEFAULT 0 CHECK (requests >= 0),
    prompt_tokens      INT          NOT NULL DEFAULT 0 CHECK (prompt_tokens >= 0),
    completion_tokens  INT          NOT NULL DEFAULT 0 CHECK (completion_tokens >= 0),
    PRIMARY KEY (subject, day, feature)
);
