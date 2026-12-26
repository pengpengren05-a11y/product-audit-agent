package com.audit.agent.model.enums;

/**
 * 决策来源，用于区分是规则、LLM 还是降级兜底。
 */
public enum AuditSource {
    RULE_ENGINE,
    LLM_EVALUATOR,
    FALLBACK
}