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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * LlmEvaluateNode 单元测试。
 *
 * 目标：验证 Fail-Safe 在节点层真的生效——任何异常/空值都被转成
 * llmFallback=true + llmDecision=MANUAL + llmConfidence=0.0，不向上抛。
 *
 * 为什么单独测节点而不是走 GraphExecutor：
 * 节点是 Fail-Safe 的实际承担者，测节点可以直接断言三个字段写入，
 * 不用绕一圈图执行。GraphExecutorTest 负责路径，这里负责字段语义。
 */
@ExtendWith(MockitoExtension.class)
class LlmEvaluateNodeTest {

    @Mock
    private ComplianceAiAssistant complianceAiAssistant;

    private LlmEvaluateNode node;

    @BeforeEach
    void setUp() {
        node = new LlmEvaluateNode(complianceAiAssistant);
    }

    /**
     * 正常路径：模型返回 PASS + 0.95。
     * 断言：三个字段写入、fallback=false、返回 proceed。
     */
    @Test
    void normalOutput_shouldWriteFieldsAndProceed() {
        when(complianceAiAssistant.audit(anyString(), anyString()))
                .thenReturn(new LlmAuditOutput(AuditDecision.PASS, 0.95, "无违规"));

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

    /**
     * 异常路径（对应阶段 1 场景 4）：模型抛 RuntimeException。
     * 关键断言：
     * - 不向上抛（方法正常返回 proceed）
     * - llmFallback=true（路由会转人工）
     * - llmDecision=MANUAL（双保险）
     * - llmConfidence=0.0（三保险，即使路由不看 fallback 也会拦）
     */
    @Test
    void exception_shouldFallbackWithoutThrowing() {
        when(complianceAiAssistant.audit(anyString(), anyString()))
                .thenThrow(new RuntimeException("timeout calling deepseek"));

        AuditState state = new AuditState();
        state.setTraceId("t-ex");
        state.setTitle("x");
        state.setDescription("y");

        // 如果这里抛异常，测试会失败，等价于断言"不抛"
        NodeResult result = node.execute(state);

        assertFalse(result.interrupted());
        assertTrue(state.isLlmFallback());
        assertEquals(AuditDecision.MANUAL, state.getLlmDecision());
        assertEquals(0.0, state.getLlmConfidence());
        assertEquals("LLM 调用异常，降级人工审核", state.getLlmReason());
    }

    /**
     * 空返回路径：DeepSeek 的 JSON Output 在 prompt 缺 "json" 关键词时可能返回空白，
     * 解析成 null 而不是抛异常。这条路径阶段 1 没覆盖，阶段 2 必须补。
     */
    @Test
    void nullOutput_shouldFallback() {
        when(complianceAiAssistant.audit(anyString(), anyString()))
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

    /**
     * decision 字段为空：解析出了对象但字段缺失。
     * 防御代码里 output.decision() == null 的分支。
     */
    @Test
    void decisionNull_shouldFallback() {
        when(complianceAiAssistant.audit(anyString(), anyString()))
                .thenReturn(new LlmAuditOutput(null, 0.0, null));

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