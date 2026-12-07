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

### Cấu hình và hành vi của Order v2

- **Timeout:** connect 200 ms; Inventory 1 s; Payment 2 s; truy vấn DB 1 s.
- **Retry:** tối đa 3 lần gọi, chỉ với lỗi kỹ thuật; backoff 100 ms, nhân đôi mỗi lần, jitter ±50%. Riêng `GET /products` khi cache còn hạn chỉ gọi Inventory một lần rồi fallback nếu lỗi, tránh chờ hết các lần retry.
- **Circuit breaker:** mỗi service có cửa sổ 10 lệnh, tối thiểu 5 lệnh trước khi đánh giá, ngưỡng lỗi 50%; mở 10 s rồi half-open với 3 lệnh thử.
- **Bulkhead:** Payment tối đa 10; Inventory tối đa 20. Khi đầy, request mới bị từ chối ngay.
- **Fallback:** `/products` dùng cache 5 phút và đánh dấu `stale`; khi cache còn hạn, lỗi ở lần gọi Inventory duy nhất sẽ trả cache thay vì retry nhiều lần. Lỗi kỹ thuật ở Payment trả `PAYMENT_PENDING` (202, `degraded=true`); Inventory không khả dụng trả `FAILED` (503, `Retry-After`).
- **Idempotency:** key thanh toán cố định `pay-<orderId>`; `POST /orders` lưu `Idempotency-Key` trong 24 giờ ở bảng `idempotency_keys` của DB orders.

Có thể đổi các tham số qua biến môi trường (xem `application.yml`, nhóm `RETRY_*`, `CB_*`, `BULKHEAD_*`, `PRODUCT_CACHE_TTL_S`, ...).

**Metrics:** `resilience4j_circuitbreaker_state`, `resilience_retries_total`, `resilience_fallbacks_total{type}`,
`resilience_bulkhead_rejected_total`, `resilience_breaker_rejected_total`, `orders_idempotent_replayed_total`.

## Prometheus và Grafana

Monitoring là tùy chọn để giảm tải RAM khi chỉ chạy demo dịch vụ. Khởi động Prometheus, Grafana và dashboard đã provision:

    docker compose --profile monitoring up -d

- Prometheus: http://localhost:9090
- Grafana: http://localhost:3000 (user `admin`, password mặc định `demo`; đổi bằng biến môi trường `GRAFANA_ADMIN_PASSWORD`)
- Dashboard: **Chaos Demo / Chaos Demo - Service Health**

Prometheus scrape `/actuator/prometheus` của cả Order, Inventory và Payment mỗi 5 giây. Dashboard hiển thị request rate, lỗi HTTP 5xx,
p95 theo endpoint, đơn hàng theo trạng thái, trạng thái circuit breaker, retry, fallback, bulkhead reject và giao dịch Payment.
Nếu máy yếu, chỉ chạy Prometheus bằng `docker compose up -d prometheus`, hoặc bỏ qua hoàn toàn profile monitoring; các endpoint
metrics vẫn có tại `http://localhost:8080/actuator/prometheus`, `http://localhost:8081/actuator/prometheus` và
`http://localhost:8082/actuator/prometheus`.

## k6 steady-state

Script `k6/order-service.js` chạy workload khoảng 10 HTTP request/giây trong 2 phút: 7 lần duyệt danh mục, 2 lần tạo đơn và 1 lần
đọc đơn mỗi giây. Như vậy 70% request là duyệt danh mục và 30% là các thao tác đặt/đọc đơn. Mỗi lần đặt đơn dùng một
`Idempotency-Key` riêng; lỗi nghiệp vụ `409 REJECTED` không bị tính là lỗi kỹ thuật của tỷ lệ thành công.

Đảm bảo các fault switch đang ở `normal`, bật Order v2 và chạy các service:

    $env:RESILIENCE_MODE = "on"
    docker compose up -d --build

Chạy k6 trong container cùng mạng Docker (không cần cài k6 trên Windows):

    $env:TEST_DURATION = "2m"
    docker compose --profile loadtest run --rm k6

Tiêu chí đạt: tỷ lệ tạo đơn thành công ít nhất 99% (không tính các kết quả nghiệp vụ `409 REJECTED`), p95 `POST /orders` không quá
800 ms, p95 `GET /orders/{id}` không quá 100 ms và `GET /products` thành công ít nhất 99%. k6 tự tạo đơn seed một lần để đo
`GET /orders/{id}`. Báo cáo cuối lệnh hiển thị số request, tỷ lệ thành công và p95. Thời lượng có thể đổi qua `TEST_DURATION`, ví dụ
`"30s"` cho lần chạy nhanh.

Để dừng riêng các công cụ tùy chọn mà vẫn giữ các service demo:

    docker compose --profile monitoring stop

## Chaos demo A/B/C và so sánh v1/v2

Chỉ chạy các script trên máy demo local. Script A dùng latency 3 giây (không dùng `hang` 300 giây), B gây lỗi Payment 100% trước commit,
C gây lỗi sau commit. Fault được đặt lại `normal` trong khối cleanup của script so sánh; nếu chỉ bật thủ công, luôn chạy lệnh Reset sau
khi kết thúc.

Đặt lỗi thủ công để chạy k6/dashboard khi fault đang bật:

    .\scripts\Set-ChaosFault.ps1 -Scenario A
    .\scripts\Set-ChaosFault.ps1 -Scenario B
    .\scripts\Set-ChaosFault.ps1 -Scenario C
    .\scripts\Set-ChaosFault.ps1 -Scenario Reset

`A`: Inventory latency 3000 ms. `B`: Payment errorRate 1, afterCommit=false. `C`: Payment errorRate 1, afterCommit=true.
Script chỉ điều khiển fault endpoint; nó không xóa dữ liệu trong PostgreSQL.
Nếu bật A thủ công, gọi `Invoke-RestMethod http://localhost:8080/products | Out-Null` sau mỗi lần khởi động lại Order v2 để làm ấm cache trước khi gây lỗi. Script so sánh A đã tự làm bước này.

Chạy so sánh tự động, lần lượt khởi động lại Order ở v1 (`RESILIENCE_MODE=off`) và v2 (`RESILIENCE_MODE=on`), đo endpoint và
đối chiếu trạng thái đơn/giao dịch:

    .\scripts\Compare-v1-v2.ps1 -Scenario All -Mode both

Có thể chạy riêng một kịch bản hoặc một mode:

    .\scripts\Compare-v1-v2.ps1 -Scenario A -Mode v2
    .\scripts\Compare-v1-v2.ps1 -Scenario B -Mode both
    .\scripts\Compare-v1-v2.ps1 -Scenario C -Mode both

Kịch bản A warm cache, gọi GET `/products` trong khi Inventory chậm và đồng thời đo GET `/orders/{id}`. B gửi sáu đơn với key riêng
để quan sát `FAILED` ở v1 và `PAYMENT_PENDING`/breaker ở v2. C gửi lại cùng POST `/orders` và Idempotency-Key rồi đếm order/payment
trong PostgreSQL; v1 dự kiến tạo thêm giao dịch, v2 dự kiến replay cùng đơn và chỉ có một giao dịch. `-PaymentFailureSamples` đổi số lần
gọi B, mặc định là 6.

### Run of show 17 phút

| Thời gian | Nội dung |
|---|---|
| 0–2 phút | Chạy `.\scripts\Set-ChaosFault.ps1 -Scenario Reset`, mở dashboard, chạy k6 steady-state 2 phút. |
| 2–7 phút | A: `.\scripts\Compare-v1-v2.ps1 -Scenario A -Mode both`; quan sát latency, cache stale và GET đơn. |
| 7–12 phút | B: `.\scripts\Compare-v1-v2.ps1 -Scenario B -Mode both`; đối chiếu FAILED với PAYMENT_PENDING/breaker. |
| 12–15 phút | C: `.\scripts\Compare-v1-v2.ps1 -Scenario C -Mode both`; đối chiếu số đơn và giao dịch sau replay. |
| 15–17 phút | Tổng kết metrics trên dashboard; xác nhận fault đã Reset. |

Ngưỡng k6 là tiêu chí steady-state; nếu chạy k6 trong lúc cố ý bật fault, ngưỡng có thể fail và đó là kết quả chaos, không phải baseline.

## Checklist nghiệm thu (mục 12)

Đánh dấu sau khi chạy trên máy trình bày; script so sánh tạo dữ liệu demo nhưng không xóa database.

- [ ] `docker compose up -d --build` chạy được từ source; PostgreSQL và ba service đều healthy, dữ liệu SKU-001..SKU-020 được nạp.
- [ ] Đặt đơn hợp lệ đi hết luồng Inventory → Payment → Order và đọc lại được từ `GET /orders/{id}`.
- [ ] Xác nhận các trạng thái CREATED, CONFIRMED, REJECTED, PAYMENT_PENDING và FAILED xuất hiện đúng trong các kịch bản phù hợp.
- [ ] Hết hàng, SKU không tồn tại và Payment DECLINED trả kết quả nghiệp vụ; các lỗi này không làm breaker mở hoặc tăng retry.
- [ ] Gửi lại cùng Idempotency-Key cho Payment và Order không tạo thêm giao dịch/đơn ở v2; kịch bản C so sánh được khác biệt v1/v2.
- [ ] Inventory latency/không khả dụng thể hiện timeout, cache stale ở v2 và GET `/orders/{id}` vẫn nhanh.
- [ ] Payment lỗi trước commit và sau commit cho kết quả FAILED/PAYMENT_PENDING cùng số payment phù hợp ở từng mode.
- [ ] Bulkhead Payment từ chối vượt ngưỡng; breaker mở, half-open rồi đóng lại sau khi dependency phục hồi.
- [ ] Địa chỉ dependency, timeout và `RESILIENCE_MODE` cấu hình qua biến môi trường; health/readiness và correlation id hoạt động.
- [ ] Prometheus scrape đủ ba service; dashboard hoặc truy vấn metrics xem được request, lỗi, p95, retry, fallback, breaker, bulkhead và trạng thái đơn.
- [ ] k6 duy trì xấp xỉ 10 HTTP req/s theo tỷ lệ 70/30; POST thành công ít nhất 99% (không tính lỗi nghiệp vụ), p95 POST ≤ 800 ms, p95 GET đơn ≤ 100 ms.
- [ ] Người khác làm theo README chạy lại được trên máy trình bày khoảng 8 GB RAM; sau demo các fault switch đã được Reset.
