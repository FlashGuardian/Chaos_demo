package com.demo.order;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Order v1: luồng đồng bộ thẳng tuột, không timeout ngắn, không retry, không circuit breaker,
 * không bulkhead, không fallback, không idempotency. Lỗi kỹ thuật ở bất kỳ bước nào -> FAILED.
 */
@Service
public class OrderService {

    public record OrderResult(String orderId, String status, boolean degraded, List<String> reasons) {}

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final String CURRENCY = "VND";

    private final OrderRepository repo;
    private final InventoryClient inventory;
    private final PaymentClient payment;
    private final MeterRegistry meters;

    public OrderService(OrderRepository repo, InventoryClient inventory, PaymentClient payment, MeterRegistry meters) {
        this.repo = repo;
        this.inventory = inventory;
        this.payment = payment;
        this.meters = meters;
    }

    public OrderResult place(OrderRequest req) {
        if (new HashSet<>(req.items().stream().map(OrderItem::sku).toList()).size() != req.items().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate sku in items");
        }

        String orderId = UUID.randomUUID().toString();
        repo.insertCreated(orderId, req.customerId(), req.items());

        // Bước 1: định giá và giữ hàng ở Inventory
        long total = 0;
        boolean reservedAny = false;
        try {
            for (OrderItem item : req.items()) {
                ApiResponse product = inventory.getProduct(item.sku());
                if (product.status() == 404) {
                    return finish(orderId, "REJECTED", "SKU_NOT_FOUND", reservedAny);
                }
                if (!product.is2xx() || product.body() == null) {
                    return finish(orderId, "FAILED", "INVENTORY_ERROR", false);
                }
                long price = product.body().path("price").asLong();

                ApiResponse reservation = inventory.reserve(orderId, item.sku(), item.quantity());
                if (reservation.status() == 409) {
                    return finish(orderId, "REJECTED", "OUT_OF_STOCK", reservedAny);
                }
                if (!reservation.is2xx()) {
                    return finish(orderId, "FAILED", "INVENTORY_ERROR", reservedAny);
                }
                reservedAny = true;
                total += price * item.quantity();
            }
        } catch (UpstreamException e) {
            log.warn("order {} inventory failure: {}", orderId, e.getMessage());
            // Inventory đang lỗi, không gọi tiếp để nhả hàng.
            return finish(orderId, "FAILED", "INVENTORY_ERROR", false);
        }
        repo.updateAmount(orderId, total);

        // Bước 2: thu tiền. v1 sinh Idempotency-Key ngẫu nhiên cho mỗi lần gọi,
        // nên gửi lại yêu cầu đồng nghĩa với một giao dịch mới (có thể thu tiền hai lần).
        try {
            ApiResponse pay = payment.charge(orderId, total, CURRENCY, UUID.randomUUID().toString());
            if (pay.is2xx() && pay.body() != null) {
                String status = pay.body().path("status").asText();
                if ("CAPTURED".equals(status)) {
                    return finish(orderId, "CONFIRMED", null, false);
                }
                if ("DECLINED".equals(status)) {
                    return finish(orderId, "REJECTED", "PAYMENT_DECLINED", true);
                }
            }
            log.warn("order {} payment unexpected response: {}", orderId, pay.status());
            return finish(orderId, "FAILED", "PAYMENT_ERROR", true);
        } catch (UpstreamException e) {
            log.warn("order {} payment failure: {}", orderId, e.getMessage());
            return finish(orderId, "FAILED", "PAYMENT_ERROR", true);
        }
    }

    /** Ghi trạng thái cuối. releaseStock: bồi hoàn (nhả hàng) theo kiểu cố gắng hết sức. */
    private OrderResult finish(String orderId, String status, String reason, boolean releaseStock) {
        List<String> reasons = reason == null ? List.of() : List.of(reason);
        if (releaseStock) {
            try {
                inventory.release(orderId);
            } catch (UpstreamException e) {
                log.warn("order {} release stock failed: {}", orderId, e.getMessage());
            }
        }
        repo.updateStatus(orderId, status, reasons);
        meters.counter("orders.processed", "status", status).increment();
        log.info("order {} -> {} {}", orderId, status, reasons);
        return new OrderResult(orderId, status, false, reasons);
    }

    public JsonNode listProducts() {
        try {
            ApiResponse r = inventory.listProducts();
            if (r.is2xx() && r.body() != null) {
                return r.body();
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Inventory returned " + r.status());
        } catch (UpstreamException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Inventory unavailable");
        }
    }
}
