package com.demo.payment;

import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Công tắc gây lỗi thủ công. Chỉ tồn tại khi faults.enabled=true (tắt hẳn ở Demo 2). */
@RestController
@RequestMapping("/admin/faults")
@ConditionalOnProperty(name = "faults.enabled", havingValue = "true")
public class FaultController {

    public record FaultRequest(String mode, Integer latencyMs, Double errorRate, Boolean afterCommit) {}

    private static final Set<String> MODES = Set.of("normal", "error", "hang");

    private final FaultService faults;

    public FaultController(FaultService faults) {
        this.faults = faults;
    }

    @GetMapping
    public FaultService.FaultConfig get() {
        return faults.current();
    }

    @PostMapping
    public FaultService.FaultConfig set(@RequestBody FaultRequest req) {
        if (req.mode() == null || !MODES.contains(req.mode())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode must be normal|error|hang");
        }
        int latency = req.latencyMs() == null ? 0 : Math.max(0, req.latencyMs());
        double rate = req.errorRate() == null ? ("error".equals(req.mode()) ? 1.0 : 0.0) : req.errorRate();
        boolean after = req.afterCommit() != null && req.afterCommit();
        FaultService.FaultConfig cfg = new FaultService.FaultConfig(req.mode(), latency, rate, after);
        faults.set(cfg);
        return cfg;
    }
}
