package com.audit.agent.graph.node.impl;

import com.audit.agent.engine.llm.ComplianceAiAssistant;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.response.LlmAuditOutput;
import com.audit.agent.rag.model.RegulationChunk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 防幻觉护栏测试：
 * LLM 同时返回合法 ruleId 和编造 ruleId 时，
 * 非法项被剔除，且 llmConfidence 被压低到 <= 0.5 触发人工复核。
 */
@ExtendWith(MockitoExtension.class)
class LlmEvaluateNodeHallucinationTest {

    @Mock
    private ComplianceAiAssistant complianceAiAssistant;

    @Test
    void illegalCitedRuleIds_shouldBeRemovedAndConfidenceLowered() {
        LlmEvaluateNode node = new LlmEvaluateNode(complianceAiAssistant);

        AuditState state = new AuditState();
        state.setTraceId("trace-hallucination");
        state.setTitle("test");
        state.setDescription("desc");
        state.setRetrievedRules(List.of(
                new RegulationChunk("AD_LAW_09_03",
                        "《中华人民共和国广告法》第九条第（三）项",
                        "通用", "不得使用绝对化用语", "v2026.1")
        ));

        when(complianceAiAssistant.audit(anyString(), anyString(), anyString()))
                .thenReturn(new LlmAuditOutput(
                        AuditDecision.PASS,
                        0.95,
                        "理由",
                        List.of("AD_LAW_09_03", "FAKE_LAW_999")
                ));

        node.execute(state);

        // 合法 ID 保留，编造 ID 剔除
        assertEquals(List.of("AD_LAW_09_03"), state.getCitedRuleIds());
        // 置信度被压低到 <= 0.5，确保 confidence_gate 转人工
        assertTrue(state.getLlmConfidence() <= 0.5);
    }
}