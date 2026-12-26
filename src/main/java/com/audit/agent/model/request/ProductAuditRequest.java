package com.audit.agent.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 商品上架合规审核请求。
 */
public record ProductAuditRequest(
        @NotBlank(message = "商品标题不能为空")
        @Size(max = 200, message = "商品标题长度不能超过 200")
        String title,

        @NotBlank(message = "商品描述不能为空")
        @Size(max = 5000, message = "商品描述长度不能超过 5000")
        String description
) {

}