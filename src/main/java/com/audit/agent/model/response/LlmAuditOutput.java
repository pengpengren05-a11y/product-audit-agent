package com.audit.agent.model.response;

import com.audit.agent.model.enums.AuditDecision;
import dev.langchain4j.model.output.structured.Description;

/**
 * LLM 结构化审核输出。
 *
 * 注意：Record 作为 AiServices 返回类型时，LangChain4j 会生成 JSON schema 指令
 * 并要求模型按字段输出。当前方案显式开启 json_object，但仍需在 Service 层
 * 用 try-catch 兜底解析失败，不能假设模型一定稳定输出。
 */
public record LlmAuditOutput(
        @Description("审核结论，只能是 PASS、REJECT 或 MANUAL")
        AuditDecision decision,

        @Description("置信度，0 到 1 之间的小数")
        double confidence,

        @Description("审核理由，简短说明判断依据")
        String reason
) {
}