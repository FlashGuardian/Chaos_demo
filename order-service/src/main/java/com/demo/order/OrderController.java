package com.demo.order;

import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class OrderController {

    private final OrderService service;
    private final OrderRepository repo;

    public OrderController(OrderService service, OrderRepository repo) {
        this.service = service;
        this.repo = repo;
    }

    /**
     * 201 CONFIRMED, 409 REJECTED (hết hàng, SKU lạ, thanh toán bị từ chối).
     * v1: 500 FAILED (lỗi kỹ thuật); Idempotency-Key bị bỏ qua.
     * v2: 202 PAYMENT_PENDING (degraded=true), 503 + Retry-After khi Inventory không khả dụng,
     *     Idempotency-Key: gửi lại cùng key nhận lại kết quả cũ (header Idempotent-Replayed: true),
     *     422 nếu cùng key khác nội dung, 409 REQUEST_IN_PROGRESS nếu đơn đầu còn đang xử lý.
     */
    @PostMapping("/orders")
    public ResponseEntity<Object> create(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody OrderRequest req) {
        OrderService.Outcome out = service.place(req, idempotencyKey);
        ResponseEntity.BodyBuilder b = ResponseEntity.status(out.httpStatus());
        if (out.httpStatus() == 503) {
            b.header("Retry-After", String.valueOf(service.retryAfterSeconds()));
        }
        if (out.replayed()) {
            b.header("Idempotent-Replayed", "true");
        }
        return b.body(out.body());
    }

    /** Chỉ đọc DB của Order, không gọi service nào khác. */
    @GetMapping("/orders/{id}")
    public OrderRepository.Order get(@PathVariable String id) {
        return repo.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
    }

    /** Bình thường trả nguyên mảng từ Inventory. Khi dùng cache (v2) trả {stale:true, ..., products:[...]}. */
    @GetMapping("/products")
    public ResponseEntity<Object> products() {
        OrderService.ProductsResult r = service.listProducts();
        if (!r.stale()) {
            return ResponseEntity.ok(r.body());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("stale", true);
        body.put("cachedAt", r.cachedAt().toString());
        body.put("ageSeconds", java.time.Duration.between(r.cachedAt(), java.time.Instant.now()).toSeconds());
        body.put("products", r.body());
        return ResponseEntity.ok().header("X-Cache", "stale").body(body);
    }
}
