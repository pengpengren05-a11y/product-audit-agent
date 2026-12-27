package com.audit.agent.controller;

import com.audit.agent.model.request.HumanReviewRequest;
import com.audit.agent.model.request.ProductAuditRequest;
import com.audit.agent.model.response.ProductAuditResponse;
import com.audit.agent.service.ProductAuditService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商品审核入口。
 *
 * 阶段 3 变更：
 * 1. 删除阶段 2 的局部 @ExceptionHandler，统一由 GlobalExceptionHandler 处理：
 *    - MethodArgumentNotValidException -> 400（参数校验失败）
 *    - IllegalArgumentException       -> 400（traceId 不存在、humanDecision 非法等）
 *    - AuditStateConflictException    -> 409（并发抢锁失败、状态不是 SUSPENDED）
 * 2. Controller 保持薄壳，只做参数接收、校验注解触发和委托，不包含业务判断。
 *
 * 为什么删除局部处理器：
 * 局部 @ExceptionHandler 优先级高于全局 @RestControllerAdvice，
 * 保留会导致同一类异常两处维护、状态码语义容易漂移。
 * 阶段 3 引入全局异常处理器后，统一收口到一处。
 */
@RestController
@RequestMapping("/api/product-audit")
public class ProductAuditController {

    private final ProductAuditService productAuditService;

    public ProductAuditController(ProductAuditService productAuditService) {
        this.productAuditService = productAuditService;
    }

    /**
     * 提交审核。
     *
     * 返回可能是 COMPLETED（直接出结论）或 SUSPENDED（挂起等人工）。
     * 调用方需要检查 response.status() 决定后续动作。
     */
    @PostMapping
    public ResponseEntity<ProductAuditResponse> audit(
            @Valid @RequestBody ProductAuditRequest request) {
        return ResponseEntity.ok(productAuditService.audit(request));
    }

    /**
     * 人工复核恢复。
     *
     * 阶段 3 错误语义：
     * - traceId 不存在 -> 400（IllegalArgumentException，全局处理器映射）
     * - decision 非法 -> 400（MethodArgumentNotValidException / IllegalArgumentException）
     * - 同一工单并发 resume，抢锁失败 -> 409（AuditStateConflictException）
     * - 工单当前状态不是 SUSPENDED（如已 COMPLETED）-> 409（AuditStateConflictException）
     *
     * 调用方根据 400 / 409 区分：
     * - 400：请求参数有问题，重试无意义
     * - 409：请求合法但和当前资源状态冲突，可刷新状态后再决定是否操作
     */
    @PostMapping("/{traceId}/resume")
    public ResponseEntity<ProductAuditResponse> resume(
            @PathVariable String traceId,
            @Valid @RequestBody HumanReviewRequest request) {
        return ResponseEntity.ok(productAuditService.resume(traceId, request));
    }
}