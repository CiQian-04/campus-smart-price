package edu.fit.trade.common;

import org.slf4j.MDC;

public record ApiResponse<T>(boolean success, T data, String message, int code, String traceId) {
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, data, "ok", 0, MDC.get("traceId"));
    }
    public static ApiResponse<Void> error(String message) {
        return error(10006,message);
    }
    public static ApiResponse<Void> error(int code,String message) {
        return new ApiResponse<>(false,null,message,code,MDC.get("traceId"));
    }
}
