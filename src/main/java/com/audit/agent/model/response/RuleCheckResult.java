package com.audit.agent.model.response;

import java.util.List;

/**
 * 规则引擎初筛结果。
 * blocked=true 表示命中硬规则，主流程必须短路，禁止继续调用 LLM。
 */
public record RuleCheckResult(
        boolean blocked,
        List<String> hitWords
) {
    public static RuleCheckResult pass() {
        return new RuleCheckResult(false, List.of());
    }

    public static RuleCheckResult block(List<String> hitWords) {
        return new RuleCheckResult(true, hitWords == null ? List.of() : List.copyOf(hitWords));
    }
}