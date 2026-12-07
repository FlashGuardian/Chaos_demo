package com.demo.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Luồng đặt hàng. RESILIENCE_MODE=off (v1): đồng bộ thẳng tuột, lỗi kỹ thuật -> FAILED (500), Idempotency-Key
 * của client bị bỏ qua, mỗi lần gọi Payment dùng key ngẫu nhiên.
 * RESILIENCE_MODE=on (v2): ResilienceGuard bọc mọi lần gọi; Payment lỗi kỹ thuật -> PAYMENT_PENDING (202,
 * degraded); Inventory không khả dụng -> FAILED (503 + Retry-After); key thanh toán cố định theo đơn;
 * POST /orders có idempotency; danh mục có cache làm fallback.
 */
@Service
public class OrderService {

    public record OrderResult(String orderId, String status, boolean degraded, List<String> reasons) {}

    /** Kết quả cuối cùng để controller trả về: mã HTTP, body, và cờ gửi lại. */
    public record Outcome(int httpStatus, Object body, boolean replayed) {}

    public record ProductsResult(JsonNode body, boolean stale, Instant cachedAt) {}

    private record CachedProducts(JsonNode body, Instant at) {}

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final String CURRENCY = "VND";

    private final OrderRepository repo;
    private final IdempotencyRepository idem;
    private final InventoryClient inventory;
    private final PaymentClient payment;
    private final ResilienceGuard guard;
    private final MeterRegistry meters;
    private final ObjectMapper mapper;
    private final Duration cacheTtl;
    private final int retryAfterSeconds;
    private final AtomicReference<CachedProducts> productCache = new AtomicReference<>();

    public OrderService(OrderRepository repo, IdempotencyRepository idem, InventoryClient inventory,
                        PaymentClient payment, ResilienceGuard guard, MeterRegistry meters, ObjectMapper mapper,
                        @Value("${resilience.cache-ttl-seconds:300}") long cacheTtlSeconds,
                        @Value("${resilience.retry-after-seconds:5}") int retryAfterSeconds) {
        this.repo = repo;
        this.idem = idem;
        this.inventory = inventory;
        this.payment = payment;
        this.guard = guard;
        this.meters = meters;
        this.mapper = mapper;
        this.cacheTtl = Duration.ofSeconds(cacheTtlSeconds);
        this.retryAfterSeconds = retryAfterSeconds;
        // Đăng ký sẵn để Prometheus thấy giá trị 0 ngay từ đầu.
        meters.counter("resilience.fallbacks", "type", "payment_pending");
        meters.counter("resilience.fallbacks", "type", "products_cache");
        meters.counter("orders.idempotent.replayed");
    }

    public int retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public Outcome place(OrderRequest req, String idempotencyKey) {
        if (new HashSet<>(req.items().stream().map(OrderItem::sku).toList()).size() != req.items().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate sku in items");
        }

        boolean useKey = guard.enabled() && idempotencyKey != null && !idempotencyKey.isBlank();
        if (!useKey) {
            return outcome(process(UUID.randomUUID().toString(), req));
        }
        if (idempotencyKey.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key must be 1-128 chars");
        }

        String hash = hashOf(req);
        String orderId = UUID.randomUUID().toString();
        if (!idem.tryStart(idempotencyKey, hash, orderId)) {
            return replay(idempotencyKey, hash);
        }
        try {
            OrderResult result = process(orderId, req);
            Outcome out = outcome(result);
            if ("FAILED".equals(result.status())) {
                // Lỗi kỹ thuật: không lưu, để client gửi lại cùng key được xử lý lại.
                idem.delete(idempotencyKey);
            } else {
                idem.complete(idempotencyKey, out.httpStatus(), toJson(result));
            }
            return out;
        } catch (RuntimeException e) {
            idem.delete(idempotencyKey);
            throw e;
        }
    }

    private Outcome replay(String key, String hash) {
        IdempotencyRepository.Entry e = idem.find(key).orElse(null);
        if (e != null && !e.requestHash().equals(hash)) {
            return new Outcome(422, Map.of("error", "IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST"), false);
        }
        if (e == null || e.httpStatus() == null) {
            return new Outcome(409, Map.of("error", "REQUEST_IN_PROGRESS"), false);
        }
        meters.counter("orders.idempotent.replayed").increment();
        try {
            return new Outcome(e.httpStatus(), mapper.readTree(e.responseBody()), true);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored idempotent response is not valid JSON", ex);
        }
    }

    private Outcome outcome(OrderResult r) {
        int code = switch (r.status()) {
            case "CONFIRMED" -> 201;
            case "REJECTED" -> 409;
            case "PAYMENT_PENDING" -> 202;
            default -> guard.enabled() && r.reasons().contains("INVENTORY_UNAVAILABLE") ? 503 : 500;
        };
        return new Outcome(code, r, false);
    }

    private OrderResult process(String orderId, OrderRequest req) {
        repo.insertCreated(orderId, req.customerId(), req.items());

        // Bước 1: định giá và giữ hàng ở Inventory
        long total = 0;
        boolean reservedAny = false;
        try {
            for (OrderItem item : req.items()) {
                ApiResponse product = inventory.getProduct(item.sku());
                if (product.status() == 404) {
                    return finish(orderId, "REJECTED", "SKU_NOT_FOUND", reservedAny, false);
                }
                if (!product.is2xx() || product.body() == null) {
                    return finish(orderId, "FAILED", "INVENTORY_ERROR", false, false);
                }
                long price = product.body().path("price").asLong();

                ApiResponse reservation = inventory.reserve(orderId, item.sku(), item.quantity());
                if (reservation.status() == 409) {
                    return finish(orderId, "REJECTED", "OUT_OF_STOCK", reservedAny, false);
                }
                if (!reservation.is2xx()) {
                    return finish(orderId, "FAILED", "INVENTORY_ERROR", reservedAny, false);
                }
                reservedAny = true;
                total += price * item.quantity();
            }
        } catch (UpstreamException e) {
            log.warn("order {} inventory failure: {}", orderId, e.getMessage());
            // Inventory đang lỗi, không gọi tiếp để nhả hàng.
            return finish(orderId, "FAILED", guard.enabled() ? "INVENTORY_UNAVAILABLE" : "INVENTORY_ERROR",
                    false, false);
        }
        repo.updateAmount(orderId, total);

        // Bước 2: thu tiền.
        // v1: Idempotency-Key ngẫu nhiên mỗi lần gọi -> gửi lại = giao dịch mới (có thể thu tiền hai lần).
        // v2: key cố định theo đơn -> retry/gửi lại luôn nhận kết quả cũ.
        String paymentKey = guard.enabled() ? "pay-" + orderId : UUID.randomUUID().toString();
        try {
            ApiResponse pay = payment.charge(orderId, total, CURRENCY, paymentKey);
            if (pay.is2xx() && pay.body() != null) {
                String status = pay.body().path("status").asText();
                if ("CAPTURED".equals(status)) {
                    return finish(orderId, "CONFIRMED", null, false, false);
                }
                if ("DECLINED".equals(status)) {
                    return finish(orderId, "REJECTED", "PAYMENT_DECLINED", true, false);
                }
            }
            log.warn("order {} payment unexpected response: {}", orderId, pay.status());
            return finish(orderId, "FAILED", "PAYMENT_ERROR", true, false);
        } catch (UpstreamException e) {
            log.warn("order {} payment failure: {}", orderId, e.getMessage());
            if (guard.enabled()) {
                // Không nhả hàng: giao dịch có thể đã ghi bên Payment, đơn chờ xử lý lại sau.
                meters.counter("resilience.fallbacks", "type", "payment_pending").increment();
                return finish(orderId, "PAYMENT_PENDING", "PAYMENT_UNAVAILABLE", false, true);
            }
            return finish(orderId, "FAILED", "PAYMENT_ERROR", true, false);
        }
    }

    /** Ghi trạng thái cuối. releaseStock: bồi hoàn (nhả hàng) theo kiểu cố gắng hết sức. */
    private OrderResult finish(String orderId, String status, String reason, boolean releaseStock,
                               boolean degraded) {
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
        return new OrderResult(orderId, status, degraded, reasons);
    }

    public ProductsResult listProducts() {
        CachedProducts availableCache = guard.enabled() ? freshCachedProducts() : null;
        try {
            ApiResponse r = availableCache == null
                    ? inventory.listProducts()
                    : inventory.listProductsWithoutRetry();
            if (r.is2xx() && r.body() != null) {
                if (guard.enabled()) {
                    productCache.set(new CachedProducts(r.body(), Instant.now()));
                }
                return new ProductsResult(r.body(), false, null);
            }
            throw new UpstreamException("INVENTORY", "HTTP " + r.status(), false);
        } catch (UpstreamException e) {
            if (guard.enabled()) {
                CachedProducts cached = freshCachedProducts();
                if (cached != null) {
                    meters.counter("resilience.fallbacks", "type", "products_cache").increment();
                    return new ProductsResult(cached.body(), true, cached.at());
                }
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Inventory unavailable and no fresh cache");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Inventory unavailable");
        }
    }

    private CachedProducts freshCachedProducts() {
        CachedProducts cached = productCache.get();
        return cached != null && Duration.between(cached.at(), Instant.now()).compareTo(cacheTtl) <= 0
                ? cached
                : null;
    }

    private String toJson(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hashOf(OrderRequest req) {
        String canonical = req.customerId() + "|" + req.items().stream()
                .sorted(Comparator.comparing(OrderItem::sku))
                .map(i -> i.sku() + ":" + i.quantity())
                .collect(Collectors.joining(","));
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
