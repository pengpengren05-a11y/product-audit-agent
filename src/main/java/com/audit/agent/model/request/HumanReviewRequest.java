package com.audit.agent.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 人工复核恢复请求。
 *
 * decision 用 @Pattern 而不是枚举类型，原因：
 * 直接接收枚举会在反序列化失败时抛 HttpMessageNotReadableException，
 * 得到的是 Spring 默认的 400 错误结构（不友好）。
 * 用 String + @Pattern 可以让校验错误走 MethodArgumentNotValidException，
 * Controller 的异常处理器能返回统一格式的 error message。
 *
 * 注意：@Pattern 的 regexp 只允许 PASS|REJECT，
 * 不允许 MANUAL——MANUAL 是模型降级标记，不是人工可给出的结论。
 */
public record HumanReviewRequest(
        @NotBlank(message = "人工审核结论不能为空")
        @Pattern(regexp = "PASS|REJECT", message = "人工审核结论只能为 PASS 或 REJECT")
        String decision,

        /** 人工备注，可为空 */
        String comment,

        /** 审核人 ID，可为空（阶段 2 不做身份校验，阶段 3 接入鉴权后必填） */
        String reviewerId
) {
}