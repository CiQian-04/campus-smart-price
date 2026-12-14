package edu.fit.trade.common;

import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final int code;

    public ApiException(String message) {
        this(HttpStatus.BAD_REQUEST, message);
    }

    public ApiException(HttpStatus status, String message) {
        this(status,codeFor(status),message);
    }

    public ApiException(HttpStatus status,int code,String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() { return status; }
    public int code() { return code; }

    static int codeFor(HttpStatus status) {
        return switch(status) {
            case UNAUTHORIZED->10002; case FORBIDDEN->10003; case TOO_MANY_REQUESTS->10004;
            case PAYLOAD_TOO_LARGE,UNSUPPORTED_MEDIA_TYPE->10005; case NOT_FOUND->10007;
            case CONFLICT->10008; case METHOD_NOT_ALLOWED->10009; case NOT_ACCEPTABLE->10010;
            default->status.is5xxServerError()?10006:10001;
        };
    }
}
