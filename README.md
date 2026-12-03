# Chaos Demo – Order / Inventory / Payment

Hiện có: PostgreSQL, Inventory (8081), Payment (8082), Order v1 (8080).

    docker compose up -d --build
    docker compose ps
    docker compose down -v    # dừng và xoá dữ liệu

Mọi request mang header `X-Correlation-Id` (tự sinh nếu client không gửi), có trong log của cả 3 service và trong response.

Order v1 (RESILIENCE_MODE=off): timeout mặc định dài (connect 30 s, read 60 s), không retry/breaker/bulkhead/fallback/idempotency.
Biến môi trường của Order: INVENTORY_URL, PAYMENT_URL, INVENTORY_READ_TIMEOUT_MS, PAYMENT_READ_TIMEOUT_MS, HTTP_CONNECT_TIMEOUT_MS, SERVER_THREADS_MAX, RESILIENCE_MODE.
