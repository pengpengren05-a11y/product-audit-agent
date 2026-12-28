package com.audit.agent.graph.node.impl;

import com.audit.agent.engine.llm.ComplianceAiAssistant;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.response.LlmAuditOutput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LlmEvaluateNodeTest {

    @Mock
    private ComplianceAiAssistant complianceAiAssistant;

    private LlmEvaluateNode node;

    @BeforeEach
    void setUp() {
        node = new LlmEvaluateNode(complianceAiAssistant);
    }

    @Test
    void normalOutput_shouldWriteFieldsAndProceed() {
        when(complianceAiAssistant.audit(anyString(), anyString(), anyString()))
                .thenReturn(new LlmAuditOutput(AuditDecision.PASS, 0.95, "无违规", List.of()));

        AuditState state = new AuditState();
        state.setTraceId("t-normal");
        state.setTitle("纯棉短袖");
        state.setDescription("舒适透气");

        NodeResult result = node.execute(state);

        assertFalse(result.interrupted());
        assertEquals(AuditDecision.PASS, state.getLlmDecision());
        assertEquals(0.95, state.getLlmConfidence());
        assertEquals("无违规", state.getLlmReason());
        assertFalse(state.isLlmFallback());
    }

    @Test
    void exception_shouldFallbackWithoutThrowing() {
        when(complianceAiAssistant.audit(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("timeout calling deepseek"));

        AuditState state = new AuditState();
        state.setTraceId("t-ex");
        state.setTitle("x");
        state.setDescription("y");

        NodeResult result = node.execute(state);

        assertFalse(result.interrupted());
        assertTrue(state.isLlmFallback());
        assertEquals(AuditDecision.MANUAL, state.getLlmDecision());
        assertEquals(0.0, state.getLlmConfidence());
        assertEquals("LLM 调用异常，降级人工审核", state.getLlmReason());
    }

    @Test
    void nullOutput_shouldFallback() {
        when(complianceAiAssistant.audit(anyString(), anyString(), anyString()))
                .thenReturn(null);

        AuditState state = new AuditState();
        state.setTraceId("t-null");
        state.setTitle("x");
        state.setDescription("y");

        NodeResult result = node.execute(state);

        assertFalse(result.interrupted());
        assertTrue(state.isLlmFallback());
        assertEquals(AuditDecision.MANUAL, state.getLlmDecision());
        assertEquals(0.0, state.getLlmConfidence());
    }

    @Test
    void decisionNull_shouldFallback() {
        when(complianceAiAssistant.audit(anyString(), anyString(), anyString()))
                .thenReturn(new LlmAuditOutput(null, 0.0, null, List.of()));

        AuditState state = new AuditState();
        state.setTraceId("t-dnull");
        state.setTitle("x");
        state.setDescription("y");

        NodeResult result = node.execute(state);

        assertFalse(result.interrupted());
        assertTrue(state.isLlmFallback());
        assertEquals(AuditDecision.MANUAL, state.getLlmDecision());
    }
}