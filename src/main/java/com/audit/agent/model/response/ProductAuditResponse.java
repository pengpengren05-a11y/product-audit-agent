package com.audit.agent.model.response;

import com.audit.agent.graph.state.AuditState;
import com.audit.agent.graph.state.GraphStatus;
import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;
import com.audit.agent.rag.model.RegulationChunk;

import java.util.ArrayList;
import java.util.List;

/**
 * 商品审核响应。
 * 阶段 4 新增 ruleVersion 与 citedRules。
 */
public record ProductAuditResponse(
        String traceId,
        AuditDecision decision,
        AuditSource source,
        List<String> hitWords,
        String reason,
        long costTimeMs,
        GraphStatus status,
        List<String> executionPath,
        String ruleVersion,
        List<CitedRuleDto> citedRules
) {

    public static ProductAuditResponse from(AuditState state, long costTimeMs) {
        List<CitedRuleDto> cited = new ArrayList<>();
        if (state.getCitedRuleIds() != null && state.getRetrievedRules() != null) {
            for (String id : state.getCitedRuleIds()) {
                for (RegulationChunk rule : state.getRetrievedRules()) {
                    if (id.equals(rule.ruleId())) {
                        cited.add(new CitedRuleDto(rule.ruleId(), rule.lawName()));
                        break;
                    }
                }
            }
        }

        return new ProductAuditResponse(
                state.getTraceId(),
                state.getFinalDecision(),
                state.getFinalSource(),
                state.getHitWords() == null ? List.of() : List.copyOf(state.getHitWords()),
                state.getFinalReason(),
                costTimeMs,
                state.getStatus(),
                state.getExecutionPath() == null ? List.of() : List.copyOf(state.getExecutionPath()),
                state.getRuleVersion(),
                List.copyOf(cited)
        );
    }
}