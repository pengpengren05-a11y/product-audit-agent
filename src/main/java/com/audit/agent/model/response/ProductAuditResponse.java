package com.audit.agent.model.response;

import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;

import java.util.List;

/**
 * 商品审核响应。
 */
public record ProductAuditResponse(
        String traceId,
        AuditDecision decision,
        AuditSource source,
        List<String> hitWords,
        String reason,
        long costTimeMs
) {
    public static ProductAuditResponse of(String traceId,
            AuditDecision decision,
            AuditSource source,
            List<String> hitWords,
            String reason,
    long costTimeMs) {
        return new ProductAuditResponse(
                traceId, decision, source,
                hitWords == null ? List.of() : List.copyOf(hitWords),
                reason, costTimeMs
        );
    }
}