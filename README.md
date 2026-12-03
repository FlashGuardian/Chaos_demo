# Chaos Demo – Order / Inventory / Payment

Hiện có: PostgreSQL, Inventory (8081), Payment (8082), Order v1/v2 (8080).

    docker compose up -d --build
    docker compose ps
    docker compose down -v    # dừng và xoá dữ liệu

Mọi request mang header `X-Correlation-Id` (tự sinh nếu client không gửi), có trong log của cả 3 service và trong response.

Order v1 (RESILIENCE_MODE=off): timeout mặc định dài (connect 30 s, read 60 s), không retry/breaker/bulkhead/fallback/idempotency.
Biến môi trường của Order: INVENTORY_URL, PAYMENT_URL, INVENTORY_READ_TIMEOUT_MS, PAYMENT_READ_TIMEOUT_MS, HTTP_CONNECT_TIMEOUT_MS, SERVER_THREADS_MAX, RESILIENCE_MODE.

## Đổi giữa v1 và v2 (cùng một codebase, khởi động lại Order)

    # v2
    $env:RESILIENCE_MODE="on";  docker compose up -d --build order-service
    # v1
    $env:RESILIENCE_MODE="off"; docker compose up -d order-service

Log khởi động của demo-order ghi `RESILIENCE_MODE=...` và timeout thực tế của từng client.

Order v2 (RESILIENCE_MODE=on): timeout connect 200 ms, read Inventory 1 s, Payment 2 s, truy vấn DB 1 s; retry tối đa 3 lần gọi
(base 100 ms, x2, jitter ±50%) chỉ với lỗi kỹ thuật; circuit breaker mỗi service (cửa sổ 10, tối thiểu 5, ngưỡng 50%, mở 10 s,
half-open 3 lệnh); bulkhead Payment 10 / Inventory 20 (đầy thì từ chối ngay); fallback: GET /products dùng cache 5 phút (đánh dấu
`stale`), Payment lỗi kỹ thuật -> PAYMENT_PENDING (202, degraded=true); Inventory không khả dụng -> FAILED (503 + Retry-After);
key thanh toán cố định `pay-<orderId>`; POST /orders có Idempotency-Key lưu 24 giờ (bảng idempotency_keys trong DB orders).
Mọi tham số đổi được bằng biến môi trường (xem application.yml: RETRY_*, CB_*, BULKHEAD_*, PRODUCT_CACHE_TTL_S, ...).

Metric mới: resilience4j_circuitbreaker_state, resilience_retries_total, resilience_fallbacks_total{type},
resilience_bulkhead_rejected_total, resilience_breaker_rejected_total, orders_idempotent_replayed_total.
