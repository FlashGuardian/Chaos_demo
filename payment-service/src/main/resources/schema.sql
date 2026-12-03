CREATE TABLE IF NOT EXISTS payments (
    id         VARCHAR(36) PRIMARY KEY,
    order_id   VARCHAR(64) NOT NULL,
    amount     BIGINT NOT NULL,
    currency   VARCHAR(8) NOT NULL,
    status     VARCHAR(16) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_payments_order ON payments(order_id);

CREATE TABLE IF NOT EXISTS idempotency_keys (
    idempotency_key VARCHAR(128) PRIMARY KEY,
    payment_id      VARCHAR(36) NOT NULL,
    created_at      TIMESTAMP NOT NULL DEFAULT now()
);
