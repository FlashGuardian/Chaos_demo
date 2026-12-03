package com.demo.inventory;

import org.springframework.stereotype.Component;

/** Giữ cấu hình gây lỗi hiện tại (trong bộ nhớ). */
@Component
public class FaultService {

    public record FaultConfig(String mode, int latencyMs, double errorRate) {}

    private volatile FaultConfig current = new FaultConfig("normal", 0, 0.0);

    public FaultConfig current() {
        return current;
    }

    public void set(FaultConfig config) {
        this.current = config;
    }
}
