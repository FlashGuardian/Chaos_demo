# Kịch bản thuyết trình Demo 1 — Fault-Tolerant Architecture

**Thời lượng:** 17 phút
**Mục tiêu:** So sánh cùng một luồng đặt hàng khi chạy Order v1 (không resilience) và v2 (có resilience), qua ba sự cố A/B/C.
**Thiết lập:** Java 21, Spring Boot 3.5, Docker Compose; Prometheus/Grafana và k6 là tùy chọn. Các lệnh dưới đây dành cho PowerShell trên Windows.

> Đây là kịch bản nói và thao tác trực tiếp. Không cần xóa database giữa các lượt chạy; script so sánh tạo dữ liệu demo và tự reset fault về `normal`.

## Chuẩn bị trước khi trình bày

- Đảm bảo Docker Desktop đang chạy và các image đã được build.
- Khởi động hệ thống và monitoring:

  ```powershell
  docker compose up -d --build
  docker compose --profile monitoring up -d
  docker compose ps
  ```

- Mở dashboard **Chaos Demo / Chaos Demo - Service Health** tại `http://localhost:3000`. Prometheus ở `http://localhost:9090`.
- Kiểm tra readiness của ba service:

  ```powershell
  Invoke-RestMethod http://localhost:8080/actuator/health/readiness
  Invoke-RestMethod http://localhost:8081/actuator/health/readiness
  Invoke-RestMethod http://localhost:8082/actuator/health/readiness
  ```

- Đặt về trạng thái bình thường, chọn v2 và chuẩn bị lệnh chạy k6:

  ```powershell
  .\scripts\Set-ChaosFault.ps1 -Scenario Reset
  $env:RESILIENCE_MODE = "on"
  docker compose up -d --build order-service
  $env:TEST_DURATION = "2m"
  ```

- Nếu không dùng dashboard, vẫn có thể theo dõi báo cáo k6 và các endpoint `/actuator/prometheus`.
- Nên mở sẵn các lệnh cần dùng để tránh mất thời gian gõ trong lúc trình bày. Chạy k6 steady-state trước buổi demo để xác nhận môi trường; nếu cần giữ đúng 17 phút, bắt đầu lần chạy 2 phút ở mốc 0.

## Run of show — 17 phút

### 0–2 phút — Giới thiệu hệ thống và steady state

**Nói:**

> “Demo này dùng một hệ thống đặt hàng gồm Order, Inventory và Payment. Order lưu đơn ở trạng thái CREATED, gọi Inventory giữ hàng, gọi Payment rồi cập nhật kết quả. Ta sẽ giữ nguyên nghiệp vụ và cùng một môi trường, chỉ đổi cách Order gọi các dependency: v1 là cách gọi cơ bản; v2 bật timeout, retry, circuit breaker, bulkhead, fallback và idempotency.”
>
> “Trước khi gây lỗi, ta lấy đường cơ sở để biết hệ thống hoạt động ra sao khi bình thường. Mục tiêu là khoảng 10 request mỗi giây, POST tạo đơn đạt ít nhất 99% thành công nếu không tính từ chối nghiệp vụ, p95 POST không quá 800 ms và p95 GET đơn không quá 100 ms.”

**Thao tác:** Bật fault reset, chạy tải steady-state:

```powershell
.\scripts\Set-ChaosFault.ps1 -Scenario Reset
$env:TEST_DURATION = "2m"
docker compose --profile loadtest run --rm k6
```

Trong lúc k6 chạy, chỉ vào dashboard: request rate, lỗi HTTP, p95, số đơn theo trạng thái và trạng thái breaker. Không nêu số đo cụ thể trước khi kết quả hiện ra.

**Chốt:** “Đây là baseline; ngưỡng k6 dùng để đánh giá steady state, không phải để kỳ vọng đạt khi cố ý bật fault.”

### 2–7 phút — Kịch bản A: Inventory chậm

**Nói:**

> “Ở kịch bản A, Inventory phản hồi chậm 3 giây. Ta quan sát hai đường đọc: GET danh mục phụ thuộc Inventory và GET một đơn đã lưu trong Order DB. Câu hỏi là lỗi ở đường phụ thuộc có làm chậm cả đường đọc đơn không?”

**Thao tác:** Chạy so sánh tự động cho A:

```powershell
.\scripts\Compare-v1-v2.ps1 -Scenario A -Mode both
```

Script tạo đơn seed, làm ấm cache, bật latency Inventory rồi đo GET `/products` và GET `/orders/{id}` ở cả v1 lẫn v2. Không cần tự bật fault riêng khi dùng script này.

**Điểm cần chỉ:**

- **v1:** không có fallback cache; GET `/products` phải chờ Inventory chậm.
- **v2:** khi cache còn hạn, chỉ gọi Inventory một lần; nếu timeout thì trả danh mục từ cache và đánh dấu `stale` thay vì chờ hết retry. Bulkhead tách tài nguyên, nên GET `/orders/{id}` vẫn nhanh.
- Đối chiếu thời gian thực tế trên output/dashboard, không cam kết một con số cố định.

**Chốt:** “Cache giúp duy trì chức năng đọc danh mục ở chế độ giảm chất lượng; bulkhead hạn chế sự cố lan sang đường đọc đơn.”

### 7–12 phút — Kịch bản B: Payment lỗi trước khi commit

**Nói:**

> “Bây giờ Payment trả lỗi kỹ thuật 100% trước khi ghi nhận giao dịch. Đây không phải lỗi nghiệp vụ như DECLINED: lỗi kỹ thuật có thể được retry và được breaker tính vào ngưỡng lỗi. Ta sẽ gửi nhiều đơn để thấy khác biệt.”

**Thao tác:**

```powershell
.\scripts\Compare-v1-v2.ps1 -Scenario B -Mode both
```

Script gửi sáu đơn với idempotency key riêng cho mỗi đơn ở mỗi mode, rồi reset fault sau từng lượt.

**Điểm cần chỉ:**

- **v1:** không có fallback; đơn thường kết thúc ở `FAILED` khi Payment không khả dụng.
- **v2:** lỗi Payment được chuyển thành `PAYMENT_PENDING` với `202` và `degraded=true`; retry/backoff và breaker giới hạn cách hệ thống tiếp tục gọi dependency hỏng.
- Trên dashboard, chỉ trạng thái breaker và metrics thực tế xuất hiện; đừng giả định breaker sẽ mở trước một số lần gọi cụ thể ngoài cấu hình đang chạy.

**Chốt:** “v2 không giả vờ rằng thanh toán đã thành công. Nó giữ đơn ở trạng thái chờ xử lý và phản hồi rõ ràng rằng hệ thống đang degraded.”

### 12–15 phút — Kịch bản C: Lỗi sau commit và gửi lại yêu cầu

**Nói:**

> “Kịch bản cuối mô phỏng tình huống khó hơn: Payment đã commit giao dịch nhưng phản hồi lỗi, khiến client có thể gửi lại yêu cầu. Nếu xử lý không idempotent, cùng một thao tác có thể tạo thêm giao dịch.”

**Thao tác:**

```powershell
.\scripts\Compare-v1-v2.ps1 -Scenario C -Mode both
```

Script đặt fault Payment ở chế độ lỗi sau commit, gửi hai lần cùng payload và cùng `Idempotency-Key`, rồi đếm order/payment tương ứng trong PostgreSQL.

**Điểm cần chỉ:**

- So sánh `orderId`, header `Idempotent-Replayed` và số bản ghi trong output.
- **v2:** lần gửi lại được nhận diện và trả kết quả cũ; cùng key không tạo thêm đơn/thanh toán.
- **v1:** đối chiếu số bản ghi thực tế với v2 để thấy rủi ro khi thiếu idempotency.

**Chốt:** “Retry chỉ an toàn khi thao tác có idempotency phù hợp; nếu không, khôi phục từ lỗi mạng có thể gây tác dụng phụ lặp.”

### 15–17 phút — Tổng kết

**Nói:**

> “Ta vừa dùng cùng hệ thống và cùng loại sự cố để thấy ba khác biệt: cache và bulkhead cô lập ảnh hưởng khi Inventory chậm; fallback và circuit breaker giúp phản hồi có kiểm soát khi Payment lỗi; idempotency ngăn việc gửi lại tạo thêm tác dụng phụ.”
>
> “Các trạng thái và metrics giúp phân biệt lỗi nghiệp vụ với lỗi kỹ thuật. Đây là baseline cho Demo 2, nơi ta sẽ đưa chaos tool vào để tạo sự cố và kiểm tra các giả thuyết tương tự.”

**Thao tác cuối:**

```powershell
.\scripts\Set-ChaosFault.ps1 -Scenario Reset
```

Xác nhận script báo cả Inventory và Payment ở chế độ `normal`, rồi chỉ vào dashboard/metrics lần cuối. Không chạy `docker compose down -v` trong phần tổng kết vì lệnh đó xóa dữ liệu database.

## Nếu có sự cố khi trình bày

- Nếu một script báo service chưa ready, kiểm tra `docker compose ps` và readiness endpoint; không tiếp tục so sánh khi service chưa khỏe.
- Nếu A chạy thủ công thay vì qua script so sánh, sau mỗi lần khởi động lại Order v2 hãy làm ấm cache trước khi bật latency:

  ```powershell
  Invoke-RestMethod http://localhost:8080/products | Out-Null
  ```

- Nếu k6 threshold fail trong lúc fault đang bật, đó là kết quả chaos chứ không phải steady-state baseline.
- Sau bất kỳ lần chạy dở dang nào, reset fault:

  ```powershell
  .\scripts\Set-ChaosFault.ps1 -Scenario Reset
  ```

- Có thể bỏ qua Grafana trên máy thiếu tài nguyên và dùng báo cáo k6 cùng metrics trực tiếp từ từng service.
