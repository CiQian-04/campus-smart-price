package edu.fit.trade.common;

import org.slf4j.MDC;

public record ApiResponse<T>(boolean success, T data, String message, int code, String traceId) {
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, data, "ok", 0, MDC.get("traceId"));
    }
    public static ApiResponse<Void> error(String message) {
        return new ApiResponse<>(false, null, message, 1, MDC.get("traceId"));
    }
}
