package com.demo.payment;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PaymentService {

    public record PaymentRequest(@NotBlank String orderId, @Min(1) long amount, @NotBlank String currency) {}

    public record Payment(String id, String orderId, long amount, String currency, String status, Instant createdAt) {}

    public record Result(Payment payment, boolean replayed) {}

    private static final RowMapper<Payment> MAPPER = (rs, i) -> new Payment(
            rs.getString("id"), rs.getString("order_id"), rs.getLong("amount"),
            rs.getString("currency"), rs.getString("status"),
            rs.getTimestamp("created_at").toInstant());

    private static final String SELECT_COLS = "p.id, p.order_id, p.amount, p.currency, p.status, p.created_at";

    private final JdbcTemplate jdbc;
    private final long declineAbove;
    private final int minMs;
    private final int maxMs;

    public PaymentService(JdbcTemplate jdbc,
                          @Value("${payment.decline-above:50000000}") long declineAbove,
                          @Value("${payment.processing.min-ms:100}") int minMs,
                          @Value("${payment.processing.max-ms:300}") int maxMs) {
        this.jdbc = jdbc;
        this.declineAbove = declineAbove;
        this.minMs = minMs;
        this.maxMs = Math.max(minMs, maxMs);
    }

    /**
     * Thu tiền giả lập, idempotent theo Idempotency-Key.
     * Lần đầu: ghi key + giao dịch trong cùng một transaction. Gọi lại: trả giao dịch cũ, không thu lần hai.
     * Hai request đồng thời cùng key: request sau chờ khoá unique rồi nhận kết quả của request trước.
     */
    @Transactional
    public Result process(String key, PaymentRequest req) {
        String newId = UUID.randomUUID().toString();
        int inserted = jdbc.update(
                "INSERT INTO idempotency_keys (idempotency_key, payment_id) VALUES (?, ?) "
                        + "ON CONFLICT (idempotency_key) DO NOTHING", key, newId);

        if (inserted == 0) {
            Payment existing = jdbc.queryForObject(
                    "SELECT " + SELECT_COLS + " FROM payments p "
                            + "JOIN idempotency_keys k ON k.payment_id = p.id WHERE k.idempotency_key = ?",
                    MAPPER, key);
            if (existing == null || !existing.orderId().equals(req.orderId())
                    || existing.amount() != req.amount() || !existing.currency().equals(req.currency())) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Idempotency-Key was already used with a different request");
            }
            return new Result(existing, true);
        }

        simulateProcessing();
        String status = req.amount() > declineAbove ? "DECLINED" : "CAPTURED";
        jdbc.update("INSERT INTO payments (id, order_id, amount, currency, status) VALUES (?, ?, ?, ?, ?)",
                newId, req.orderId(), req.amount(), req.currency(), status);
        Payment created = jdbc.queryForObject(
                "SELECT " + SELECT_COLS + " FROM payments p WHERE p.id = ?", MAPPER, newId);
        return new Result(created, false);
    }

    public Payment get(String id) {
        try {
            return jdbc.queryForObject(
                    "SELECT " + SELECT_COLS + " FROM payments p WHERE p.id = ?", MAPPER, id);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        }
    }

    /** Idempotency-Key chỉ nhớ 24 giờ; bản ghi giao dịch thì giữ lại. */
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
    public void purgeExpiredKeys() {
        jdbc.update("DELETE FROM idempotency_keys WHERE created_at < now() - interval '24 hours'");
    }

    private void simulateProcessing() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(minMs, maxMs + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
