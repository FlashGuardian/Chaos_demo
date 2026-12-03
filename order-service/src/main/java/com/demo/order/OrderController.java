package com.demo.order;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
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
     * 201 CONFIRMED, 409 REJECTED (hết hàng, SKU lạ, thanh toán bị từ chối), 500 FAILED (lỗi kỹ thuật).
     * v1 nhận Idempotency-Key nhưng bỏ qua; v2 sẽ dùng.
     */
    @PostMapping("/orders")
    public ResponseEntity<OrderService.OrderResult> create(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody OrderRequest req) {
        OrderService.OrderResult result = service.place(req);
        HttpStatus code = switch (result.status()) {
            case "CONFIRMED" -> HttpStatus.CREATED;
            case "REJECTED" -> HttpStatus.CONFLICT;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return ResponseEntity.status(code).body(result);
    }

    /** Chỉ đọc DB của Order, không gọi service nào khác. */
    @GetMapping("/orders/{id}")
    public OrderRepository.Order get(@PathVariable String id) {
        return repo.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
    }

    @GetMapping("/products")
    public JsonNode products() {
        return service.listProducts();
    }
}
