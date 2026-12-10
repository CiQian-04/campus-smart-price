package edu.fit.trade.common;

import org.slf4j.LoggerFactory;
import org.springframework.dao.*;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ErrorHandler {
    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> business(ApiException e) { return error(e.status(), e.getMessage()); }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> input(Exception e) { return error(HttpStatus.BAD_REQUEST, "请求参数缺失或格式不正确"); }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<?> duplicate() { return error(HttpStatus.BAD_REQUEST, "该记录已存在"); }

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
        return ResponseEntity.status(status).body(ApiResponse.error(message));
    }
}
