package com.demo.order;

import java.time.OffsetDateTime;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class OrderRepository {

    public record Order(String id, String customerId, String status, long amount, List<String> reasons,
                        Instant createdAt, Instant updatedAt, List<OrderItem> items) {}

    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc,
                           @org.springframework.beans.factory.annotation.Value("${resilience.mode:off}") String mode,
                           @org.springframework.beans.factory.annotation.Value("${resilience.db-query-timeout-s:1}") int queryTimeoutS) {
        this.jdbc = jdbc;
        if ("on".equalsIgnoreCase(mode)) {
            jdbc.setQueryTimeout(queryTimeoutS);   // v2: truy vấn DB tối đa 1 s
        }
    }

    @Transactional
    public void insertCreated(String id, String customerId, List<OrderItem> items) {
        jdbc.update("INSERT INTO orders (id, customer_id, status, amount) VALUES (?, ?, 'CREATED', 0)", id, customerId);
        for (OrderItem item : items) {
            jdbc.update("INSERT INTO order_items (order_id, sku, quantity) VALUES (?, ?, ?)",
                    id, item.sku(), item.quantity());
        }
    }

    public void updateAmount(String id, long amount) {
        jdbc.update("UPDATE orders SET amount = ?, updated_at = now() WHERE id = ?", amount, id);
    }

    public void updateStatus(String id, String status, List<String> reasons) {
        String reason = reasons.isEmpty() ? null : String.join(",", reasons);
        jdbc.update("UPDATE orders SET status = ?, reason = ?, updated_at = now() WHERE id = ?", status, reason, id);
    }

    public Optional<Order> find(String id) {
        List<Order> rows = jdbc.query(
                "SELECT id, customer_id, status, amount, reason, created_at, updated_at FROM orders WHERE id = ?",
                (rs, i) -> {
                    String reason = rs.getString("reason");
                    return new Order(rs.getString("id"), rs.getString("customer_id"), rs.getString("status"),
                            rs.getLong("amount"),
                            reason == null ? List.of() : Arrays.asList(reason.split(",")),
                            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                            rs.getObject("updated_at", OffsetDateTime.class).toInstant(),
                            List.of());
                }, id);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Order o = rows.get(0);
        List<OrderItem> items = jdbc.query(
                "SELECT sku, quantity FROM order_items WHERE order_id = ? ORDER BY sku",
                (rs, i) -> new OrderItem(rs.getString("sku"), rs.getInt("quantity")), id);
        return Optional.of(new Order(o.id(), o.customerId(), o.status(), o.amount(), o.reasons(),
                o.createdAt(), o.updatedAt(), items));
    }
}
