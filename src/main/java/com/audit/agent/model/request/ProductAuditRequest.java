package com.audit.agent.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 商品审核请求。
 *
 * 阶段 2 变更：新增 productId / category / price 三个可选字段，
 * 对应 AuditState 的商品字段。它们不是必填的（阶段 1 的调用方只传 title/description 也能工作），
 * 保持向后兼容，避免破坏阶段 1 已有的调用方或测试。
 */
public record ProductAuditRequest(
        /** 商品 ID，可选。阶段 2 不透传给 LLM，只存进 state 备查 */
        String productId,

        @NotBlank(message = "商品标题不能为空")
        @Size(max = 200, message = "商品标题长度不能超过 200")
        String title,

        @NotBlank(message = "商品描述不能为空")
        @Size(max = 5000, message = "商品描述长度不能超过 5000")
        String description,

        /** 类目，可选。阶段 2 只存不判，阶段 3 可接入类目规则 */
        String category,

        /** 价格，可选。@Positive 拒绝 0 和负数，null 时校验通过（可选字段） */
        @Positive(message = "价格必须大于 0")
        Double price
) {
}