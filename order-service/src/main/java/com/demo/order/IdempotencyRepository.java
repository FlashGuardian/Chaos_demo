package com.demo.order;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

/** Idempotency-Key cho POST /orders (chỉ dùng ở v2). Lưu 24 giờ, job định kỳ xoá key cũ. */
@Repository
public class IdempotencyRepository {

    public record Entry(String requestHash, String orderId, Integer httpStatus, String responseBody) {}

    private final JdbcTemplate jdbc;

    public IdempotencyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** true nếu key mới và đã được giữ chỗ; false nếu key đã tồn tại. */
    public boolean tryStart(String key, String requestHash, String orderId) {
        return jdbc.update("INSERT INTO idempotency_keys (idempotency_key, request_hash, order_id) "
                + "VALUES (?, ?, ?) ON CONFLICT (idempotency_key) DO NOTHING", key, requestHash, orderId) == 1;
    }

    public Optional<Entry> find(String key) {
        List<Entry> rows = jdbc.query(
                "SELECT request_hash, order_id, http_status, response_body FROM idempotency_keys WHERE idempotency_key = ?",
                (rs, i) -> new Entry(rs.getString("request_hash"), rs.getString("order_id"),
                        (Integer) rs.getObject("http_status"), rs.getString("response_body")), key);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public void complete(String key, int httpStatus, String responseBody) {
        jdbc.update("UPDATE idempotency_keys SET http_status = ?, response_body = ? WHERE idempotency_key = ?",
                httpStatus, responseBody, key);
    }

    public void delete(String key) {
        jdbc.update("DELETE FROM idempotency_keys WHERE idempotency_key = ?", key);
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 3_600_000)
    public void purgeOld() {
        jdbc.update("DELETE FROM idempotency_keys WHERE created_at < now() - interval '24 hours'");
    }
}
