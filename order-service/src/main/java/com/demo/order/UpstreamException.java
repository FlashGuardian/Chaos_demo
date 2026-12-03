package com.demo.order;

/** Lỗi kỹ thuật khi gọi service khác: timeout, mất kết nối, không kết nối được. */
public class UpstreamException extends RuntimeException {

    private final String service;

    public UpstreamException(String service, Throwable cause) {
        super(service + " call failed: " + cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
        this.service = service;
    }

    public String service() {
        return service;
    }
}
