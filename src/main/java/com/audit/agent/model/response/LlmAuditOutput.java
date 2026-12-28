package com.audit.agent.model.response;

import com.audit.agent.model.enums.AuditDecision;
import dev.langchain4j.model.output.structured.Description;

import java.util.List;

/**
 * LLM 结构化审核输出。
 * 阶段 4 新增 citedRuleIds：模型引用的法规 ruleId 列表。
 */
public record LlmAuditOutput(
        @Description("审核结论，只能是 PASS、REJECT 或 MANUAL")
        AuditDecision decision,

        @Description("置信度，0 到 1 之间的小数")
        double confidence,

        @Description("审核理由，简短说明判断依据")
        String reason,

        @Description("引用的法规 ruleId 列表；必须来自提供的法规条文，无引用时返回空数组")
        List<String> citedRuleIds
) {
}