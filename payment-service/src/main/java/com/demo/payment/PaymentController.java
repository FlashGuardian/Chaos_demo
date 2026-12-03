package com.demo.payment;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Valid;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
public class PaymentController {

    public record PaymentResponse(String paymentId, String orderId, long amount, String currency,
                                  String status, Instant createdAt, boolean replayed) {}

    private static final Logger log = LoggerFactory.getLogger(PaymentController.class);

    private final PaymentService service;
    private final FaultService faults;
    private final MeterRegistry meters;

    public PaymentController(PaymentService service, FaultService faults, MeterRegistry meters) {
        this.service = service;
        this.faults = faults;
        this.meters = meters;
    }

    /** 201 khi tạo giao dịch mới (kể cả DECLINED, vì đó là kết quả nghiệp vụ), 200 khi replay cùng key. */
    @PostMapping("/payments")
    public ResponseEntity<PaymentResponse> create(@RequestHeader("Idempotency-Key") String key,
                                                  @Valid @RequestBody PaymentService.PaymentRequest req) {
        if (key.isBlank() || key.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key must be 1-128 chars");
        }
        PaymentService.Result result = service.process(key, req);
        PaymentService.Payment p = result.payment();

        meters.counter("payments.processed",
                "status", p.status(), "replayed", String.valueOf(result.replayed())).increment();
        log.info("payment {} order={} amount={} status={} replayed={}",
                p.id(), p.orderId(), p.amount(), p.status(), result.replayed());

        // Kịch bản C: giao dịch đã ghi DB nhưng client chỉ nhận 500, nên sẽ gửi lại cùng yêu cầu.
        if (faults.shouldFailAfterCommit()) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "fault injected (after commit)");
        }
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(toResponse(p, result.replayed()));
    }

    @GetMapping("/payments/{id}")
    public PaymentResponse get(@PathVariable String id) {
        return toResponse(service.get(id), false);
    }

    private PaymentResponse toResponse(PaymentService.Payment p, boolean replayed) {
        return new PaymentResponse(p.id(), p.orderId(), p.amount(), p.currency(), p.status(), p.createdAt(), replayed);
    }
}
