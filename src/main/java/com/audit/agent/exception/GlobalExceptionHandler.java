package com.audit.agent.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * 全局异常处理器。
 *
 * 状态码约定：
 * - AuditStateConflictException -> 409
 * - IllegalArgumentException      -> 400
 * - MethodArgumentNotValidException -> 400
 *
 * 其他运行时异常不在这里捕获，让其冒泡为 500，
 * 避免把服务端 bug 误报为客户端错误、掩盖故障。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(AuditStateConflictException.class)
    public ResponseEntity<Map<String, String>> handleConflict(AuditStateConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> handleValidation(
            MethodArgumentNotValidException ex) {
        FieldError fieldError = ex.getBindingResult().getFieldError();
        String message = fieldError == null ? "参数校验失败" : fieldError.getDefaultMessage();
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }
}