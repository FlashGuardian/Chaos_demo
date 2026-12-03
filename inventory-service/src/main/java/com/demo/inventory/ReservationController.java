package com.demo.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ReservationController {

    public record ReservationRequest(@NotBlank String orderId, @NotBlank String sku, @Min(1) int quantity) {}

    private final JdbcTemplate jdbc;

    public ReservationController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Idempotent theo (orderId, sku): gọi lại trả 200, không trừ kho lần hai. 409 nếu không đủ hàng. */
    @PostMapping("/reservations")
    @Transactional
    public ResponseEntity<Map<String, Object>> reserve(@Valid @RequestBody ReservationRequest req) {
        Integer existing = jdbc.queryForObject(
                "SELECT count(*) FROM reservations WHERE order_id = ? AND sku = ?",
                Integer.class, req.orderId(), req.sku());
        if (existing != null && existing > 0) {
            return ResponseEntity.ok(body(req, true));
        }

        int updated = jdbc.update(
                "UPDATE products SET stock = stock - ? WHERE sku = ? AND stock >= ?",
                req.quantity(), req.sku(), req.quantity());
        if (updated == 0) {
            Integer exists = jdbc.queryForObject(
                    "SELECT count(*) FROM products WHERE sku = ?", Integer.class, req.sku());
            if (exists == null || exists == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "SKU not found");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Insufficient stock");
        }

        jdbc.update("INSERT INTO reservations (order_id, sku, quantity) VALUES (?, ?, ?)",
                req.orderId(), req.sku(), req.quantity());
        return ResponseEntity.status(HttpStatus.CREATED).body(body(req, false));
    }

    /** Nhả hàng (bồi hoàn). Idempotent: không có reservation vẫn trả 204. */
    @DeleteMapping("/reservations/{orderId}")
    @Transactional
    public ResponseEntity<Void> release(@PathVariable String orderId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT sku, quantity FROM reservations WHERE order_id = ?", orderId);
        for (Map<String, Object> row : rows) {
            jdbc.update("UPDATE products SET stock = stock + ? WHERE sku = ?",
                    row.get("quantity"), row.get("sku"));
        }
        jdbc.update("DELETE FROM reservations WHERE order_id = ?", orderId);
        return ResponseEntity.noContent().build();
    }

    private Map<String, Object> body(ReservationRequest req, boolean replayed) {
        return Map.of("orderId", req.orderId(), "sku", req.sku(),
                "quantity", req.quantity(), "status", "RESERVED", "replayed", replayed);
    }
}
