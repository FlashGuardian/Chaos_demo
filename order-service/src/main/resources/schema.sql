CREATE TABLE IF NOT EXISTS orders (
    id          VARCHAR(36) PRIMARY KEY,
    customer_id VARCHAR(64) NOT NULL,
    status      VARCHAR(20) NOT NULL,
    amount      BIGINT NOT NULL DEFAULT 0,
    reason      VARCHAR(128),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS order_items (
    order_id VARCHAR(36) NOT NULL REFERENCES orders(id),
    sku      VARCHAR(32) NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (order_id, sku)
);

-- v2: idempotency cho POST /orders (lưu 24 giờ, xoá bằng job định kỳ)
CREATE TABLE IF NOT EXISTS idempotency_keys (
    idempotency_key VARCHAR(128) PRIMARY KEY,
    request_hash    VARCHAR(64) NOT NULL,
    order_id        VARCHAR(36) NOT NULL,
    http_status     INT,
    response_body   TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
