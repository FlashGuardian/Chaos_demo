package com.demo.payment;

import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Component;

/** Giữ cấu hình gây lỗi hiện tại (trong bộ nhớ). Luôn là bean; mặc định normal nên vô hại khi faults tắt. */
@Component
public class FaultService {

    /**
     * afterCommit=false: lỗi xảy ra TRƯỚC khi xử lý (không thu tiền, dùng cho kịch bản B).
     * afterCommit=true: giao dịch đã ghi DB rồi mới trả 500, giống "mất response" (dùng cho kịch bản C).
     */
    public record FaultConfig(String mode, int latencyMs, double errorRate, boolean afterCommit) {}

    private volatile FaultConfig current = new FaultConfig("normal", 0, 0.0, false);

    public FaultConfig current() {
        return current;
    }

    public void set(FaultConfig config) {
        this.current = config;
    }

    public boolean shouldFailBefore() {
        FaultConfig f = current;
        return "error".equals(f.mode()) && !f.afterCommit() && roll(f.errorRate());
    }

    public boolean shouldFailAfterCommit() {
        FaultConfig f = current;
        return "error".equals(f.mode()) && f.afterCommit() && roll(f.errorRate());
    }

    private boolean roll(double rate) {
        return ThreadLocalRandom.current().nextDouble() < rate;
    }
}
