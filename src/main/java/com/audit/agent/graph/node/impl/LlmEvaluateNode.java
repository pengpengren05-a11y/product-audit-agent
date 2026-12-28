package com.audit.agent.graph.node.impl;

import com.audit.agent.engine.llm.ComplianceAiAssistant;
import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.response.LlmAuditOutput;
import com.audit.agent.rag.model.RegulationChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * LLM 评估节点。
 *
 * 阶段 4：
 * - 将 retrievedRules 格式化为 [ruleId] lawName: content 传入 LLM
 * - 校验 citedRuleIds 合法性：只保留 retrievedRules 中存在的 ruleId
 * - 发现编造的 ruleId 时剔除、WARN，并把 llmConfidence 压低到 <= 0.5，
 *   让 confidence_gate 强制转人工
 */
@Component
public class LlmEvaluateNode implements AuditNode {

    private static final Logger log = LoggerFactory.getLogger(LlmEvaluateNode.class);

    private final ComplianceAiAssistant complianceAiAssistant;

    public LlmEvaluateNode(ComplianceAiAssistant complianceAiAssistant) {
        this.complianceAiAssistant = complianceAiAssistant;
    }

    @Override
    public String name() {
        return "llm_evaluate";
    }

    @Override
    public NodeResult execute(AuditState state) {
        try {
            String regulations = formatRegulations(state.getRetrievedRules());
            LlmAuditOutput output = complianceAiAssistant.audit(
                    state.getTitle(), state.getDescription(), regulations);

            if (output == null || output.decision() == null) {
                markFallback(state, "LLM 返回为空，降级人工审核");
                return NodeResult.proceed();
            }

            state.setLlmDecision(output.decision());
            double c = output.confidence();
            if (Double.isNaN(c) || c < 0.0 || c > 1.0) {
                log.warn("LLM 返回非法 confidence={}，traceId={}，按 0 处理转人工",
                        c, state.getTraceId());
                c = 0.0;
            }
            state.setLlmConfidence(c);
            state.setLlmReason(output.reason());

            state.setLlmFallback(false);

            // 防幻觉硬护栏：校验 citedRuleIds
            validateCitedRules(state, output.citedRuleIds());
        } catch (Exception ex) {
            log.error("LLM 评估异常，traceId={}，降级人工审核", state.getTraceId(), ex);
            markFallback(state, "LLM 调用异常，降级人工审核");
        }
        return NodeResult.proceed();
    }

    private String formatRegulations(List<RegulationChunk> rules) {
        if (rules == null || rules.isEmpty()) {
            return "(无可用法规条文)";
        }
        StringBuilder sb = new StringBuilder();
        for (RegulationChunk rule : rules) {
            sb.append('[').append(rule.ruleId()).append("] ")
                    .append(rule.lawName()).append(": ")
                    .append(rule.content()).append('\n');
        }
        return sb.toString();
    }

    /**
     * 校验 LLM 返回的 citedRuleIds：
     * - 只保留 retrievedRules 中存在的 ruleId
     * - 存在非法 ruleId 时剔除，把 llmConfidence 压低到 min(confidence, 0.5)
     */
    private void validateCitedRules(AuditState state, List<String> citedRuleIds) {
        if (citedRuleIds == null || citedRuleIds.isEmpty()) {
            state.setCitedRuleIds(List.of());
            return;
        }
        Set<String> allowed = new HashSet<>();
        if (state.getRetrievedRules() != null) {
            for (RegulationChunk rule : state.getRetrievedRules()) {
                allowed.add(rule.ruleId());
            }
        }

        List<String> valid = new ArrayList<>();
        List<String> illegal = new ArrayList<>();
        for (String id : citedRuleIds) {
            if (id == null || id.isBlank()) {
                continue;
            }
            if (allowed.contains(id)) {
                if (!valid.contains(id)) {
                    valid.add(id);
                }
            } else {
                illegal.add(id);
            }
        }

        state.setCitedRuleIds(valid);

        if (!illegal.isEmpty()) {
            log.warn("LLM 返回非法 citedRuleIds，traceId={}, illegal={}, valid={}",
                    state.getTraceId(), illegal, valid);
            state.setLlmConfidence(Math.min(state.getLlmConfidence(), 0.5));
        }
    }

    private void markFallback(AuditState state, String reason) {
        state.setLlmDecision(AuditDecision.MANUAL);
        state.setLlmConfidence(0.0);
        state.setLlmReason(reason);
        state.setLlmFallback(true);
        state.setCitedRuleIds(List.of());
    }
}