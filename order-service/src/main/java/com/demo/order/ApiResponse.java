package com.demo.order;

import com.fasterxml.jackson.databind.JsonNode;

/** Kết quả HTTP của một lần gọi service khác (mã trạng thái + body JSON nếu có). */
public record ApiResponse(int status, JsonNode body) {

    public boolean is2xx() {
        return status >= 200 && status < 300;
    }

    public boolean is5xx() {
        return status >= 500;
    }
}
