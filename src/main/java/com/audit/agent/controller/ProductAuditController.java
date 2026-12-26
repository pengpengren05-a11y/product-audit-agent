package com.audit.agent.controller;

import com.audit.agent.model.request.HumanReviewRequest;
import com.audit.agent.model.request.ProductAuditRequest;
import com.audit.agent.model.response.ProductAuditResponse;
import com.audit.agent.service.ProductAuditService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 商品审核入口。
 *
 * 阶段 2 变更：
 * 1. 新增 resume 接口
 * 2. 新增异常处理器，把 IllegalStateException / IllegalArgumentException
 *    转成 400 + 结构化 error body，而不是 Spring 默认的 500 堆栈
 *
 * 为什么异常处理器用 @ExceptionHandler 局部处理而不是 @ControllerAdvice 全局：
 * 阶段 2 只需要本 Controller 的异常被正确映射，全局处理会引入"影响面"讨论，
 * 超出阶段 2 范围。阶段 3 如果多个 Controller 都需要，再抽取全局。
 */
@RestController
@RequestMapping("/api/product-audit")
public class ProductAuditController {

    private final ProductAuditService productAuditService;

    public ProductAuditController(ProductAuditService productAuditService) {
        this.productAuditService = productAuditService;
    }

    /**
     * 提交审核。返回可能是 COMPLETED（直接出结论）或 SUSPENDED（挂起等人工）。
     * 调用方需要检查 response.status() 决定后续动作。
     */
    @PostMapping
    public ResponseEntity<ProductAuditResponse> audit(
            @Valid @RequestBody ProductAuditRequest request) {
        return ResponseEntity.ok(productAuditService.audit(request));
    }

    /**
     * 人工复核恢复。
     * path 里的 traceId 是 audit() 返回的那个；body 里 decision 必须是 PASS 或 REJECT。
     *
     * 可能的错误：
     * - traceId 不存在 -> 400（IllegalArgumentException）
     * - traceId 存在但状态不是 SUSPENDED -> 400（IllegalStateException，Controller 统一转 400）
     * - decision 非法 -> 400（MethodArgumentNotValidException）
     * 三种错误都被下面的异常处理器映射为 400 + {"error": "..."}，
     * 调用方只需要读 error 字段，不需要解析 Spring 默认的错误结构
     */
    @PostMapping("/{traceId}/resume")
    public ResponseEntity<ProductAuditResponse> resume(
            @PathVariable String traceId,
            @Valid @RequestBody HumanReviewRequest request) {
        return ResponseEntity.ok(productAuditService.resume(traceId, request));
    }

    /**
     * JSR-303 校验失败处理。取第一个 FieldError 的信息返回，
     * 阶段 2 不做多错误聚合（返回结构简单，调用方易处理）。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> handleValidation(
            MethodArgumentNotValidException ex) {
        FieldError fieldError = ex.getBindingResult().getFieldError();
        String message = fieldError == null ? "参数校验失败" : fieldError.getDefaultMessage();
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    /**
     * 业务/参数异常统一映射为 400。
     *
     * 为什么 IllegalArgumentException 和 IllegalStateException 都映射 400：
     * - IllegalArgumentException：traceId 找不到、humanDecision 非法，都是调用方传参问题
     * - IllegalStateException：状态不对（比如对 COMPLETED 的 traceId resume），
     *   也是调用方调用时机错误，本质是客户端问题而不是服务端故障
     * 服务端内部真正的异常（NPE、DB 不可用）不在这里捕获，让它冒泡为 500，
     * 避免把"服务端 bug"误报为"客户端错误"掩盖故障
     */
    @ExceptionHandler({IllegalStateException.class, IllegalArgumentException.class})
    public ResponseEntity<Map<String, String>> handleBadRequest(RuntimeException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
    }
}