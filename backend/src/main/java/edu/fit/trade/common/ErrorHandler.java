package edu.fit.trade.common;

import org.slf4j.LoggerFactory;
import org.springframework.dao.*;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ErrorHandler {
    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> business(ApiException e) {
        return ResponseEntity.status(e.status()).contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.error(e.code(),e.getMessage()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class, MissingServletRequestPartException.class,
            MissingServletRequestParameterException.class})
    ResponseEntity<?> input(Exception e) { return error(HttpStatus.BAD_REQUEST, "请求参数缺失或格式不正确"); }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> tooLarge() { return error(HttpStatus.PAYLOAD_TOO_LARGE, "照片不能超过 5 MB"); }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<?> media() { return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "不支持此提交格式，请使用页面上传照片"); }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<?> duplicate() { return error(HttpStatus.CONFLICT, "该记录已存在"); }

    @ExceptionHandler(TransientDataAccessException.class)
    ResponseEntity<?> concurrency(TransientDataAccessException e) {
        if(e instanceof org.springframework.dao.ConcurrencyFailureException)
            return error(HttpStatus.CONFLICT, "数据正在更新，请刷新后重试");
        LoggerFactory.getLogger(getClass()).warn("event=temporary_data_failure",e);
        return error(HttpStatus.SERVICE_UNAVAILABLE, "服务暂时不可用，请稍后重试");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<?> method(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).headers(e.getHeaders())
                .contentType(MediaType.APPLICATION_JSON).body(ApiResponse.error(10009,"接口不支持该请求方法"));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<?> accept() { return error(HttpStatus.NOT_ACCEPTABLE,"接口无法返回所请求的格式"); }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<?> integrity() { return error(HttpStatus.BAD_REQUEST, "提交的数据超出限制或引用无效"); }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<?> notFound() { return error(HttpStatus.NOT_FOUND, "接口不存在"); }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unexpected(Exception e) {
        LoggerFactory.getLogger(ErrorHandler.class).error("请求处理失败", e);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "服务暂时不可用");
    }

    private ResponseEntity<?> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(ApiResponse.error(ApiException.codeFor(status),message));
    }
}
