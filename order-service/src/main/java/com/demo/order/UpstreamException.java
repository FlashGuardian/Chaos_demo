package com.demo.order;

/**
 * Lỗi kỹ thuật khi gọi service khác: timeout, mất kết nối, HTTP 5xx (v2), breaker mở hoặc bulkhead đầy.
 * rejected = true: bị từ chối ngay tại Order (breaker/bulkhead), không gửi request đi và không retry.
 */
public class UpstreamException extends RuntimeException {

    private final String service;
    private final boolean rejected;

    public UpstreamException(String service, Throwable cause) {
        super(service + " call failed: " + cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
        this.service = service;
        this.rejected = false;
    }

    public UpstreamException(String service, String message, boolean rejected) {
        super(service + " call failed: " + message);
        this.service = service;
        this.rejected = rejected;
    }

    public String service() {
        return service;
    }

    public boolean rejected() {
        return rejected;
    }
}
