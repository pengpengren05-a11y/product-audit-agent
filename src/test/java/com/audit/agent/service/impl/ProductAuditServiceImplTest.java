package com.audit.agent.service.impl;

import com.audit.agent.engine.llm.ComplianceAiAssistant;
import com.audit.agent.engine.rule.RuleEngineService;
import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;
import com.audit.agent.model.request.ProductAuditRequest;
import com.audit.agent.model.response.LlmAuditOutput;
import com.audit.agent.model.response.ProductAuditResponse;
import com.audit.agent.model.response.RuleCheckResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductAuditServiceImplTest {

    @Mock
    private RuleEngineService ruleEngineService;

    @Mock
    private ComplianceAiAssistant complianceAiAssistant;

    private ProductAuditServiceImpl service;

    @BeforeEach
    void setUp() {
        // 直接构造，阈值与 yml 默认值一致
        service = new ProductAuditServiceImpl(ruleEngineService, complianceAiAssistant, 0.75);
    }

    /**
     * 场景 1：命中硬规则，返回 REJECT / RULE_ENGINE，且 LLM 不被调用。
     */
    @Test
    void shouldRejectWhenRuleEngineBlocked_andNeverCallLlm() {
        ProductAuditRequest request = new ProductAuditRequest(
                "全网第一好物", "描述内容");
        when(ruleEngineService.check(anyString(), anyString()))
                .thenReturn(RuleCheckResult.block(List.of("全网第一")));

        ProductAuditResponse response = service.audit(request);

        assertEquals(AuditDecision.REJECT, response.decision());
        assertEquals(AuditSource.RULE_ENGINE, response.source());
        assertEquals(List.of("全网第一"), response.hitWords());

        // 核心断言：Fail-Fast，LLM 不得被调用
        verifyNoInteractions(complianceAiAssistant);
    }

    /**
     * 场景 2：规则放行，LLM 返回高置信度 PASS，最终 PASS / LLM_EVALUATOR。
     */
    @Test
    void shouldPassWhenLlmHighConfidence() {
        ProductAuditRequest request = new ProductAuditRequest(
                "纯棉短袖", "舒适透气");
        when(ruleEngineService.check(anyString(), anyString()))
                .thenReturn(RuleCheckResult.pass());
        when(complianceAiAssistant.audit(anyString(), anyString()))
                .thenReturn(new LlmAuditOutput(AuditDecision.PASS, 0.95, "文案无违规"));

        ProductAuditResponse response = service.audit(request);

        assertEquals(AuditDecision.PASS, response.decision());
        assertEquals(AuditSource.LLM_EVALUATOR, response.source());
        verify(complianceAiAssistant).audit(request.title(), request.description());
    }

    /**
     * 场景 3：LLM 返回低置信度 PASS，被置信度闸门强制覆写为 MANUAL。
     */
    @Test
    void shouldOverrideToManualWhenConfidenceBelowThreshold() {
        ProductAuditRequest request = new ProductAuditRequest(
                "普通商品", "普通描述");
        when(ruleEngineService.check(anyString(), anyString()))
                .thenReturn(RuleCheckResult.pass());
        when(complianceAiAssistant.audit(anyString(), anyString()))
                .thenReturn(new LlmAuditOutput(AuditDecision.PASS, 0.60, "不确定是否合规"));

        ProductAuditResponse response = service.audit(request);

        assertEquals(AuditDecision.MANUAL, response.decision());
        assertEquals(AuditSource.LLM_EVALUATOR, response.source());
    }

    /**
     * 场景 4：LLM 抛出超时/运行时异常，不向上抛，降级 MANUAL / FALLBACK。
     */
    @Test
    void shouldFallbackToManualWhenLlmThrows() {
        ProductAuditRequest request = new ProductAuditRequest(
                "普通商品", "普通描述");
        when(ruleEngineService.check(anyString(), anyString()))
                .thenReturn(RuleCheckResult.pass());
        when(complianceAiAssistant.audit(anyString(), anyString()))
                .thenThrow(new RuntimeException("timeout calling deepseek"));

        ProductAuditResponse response = service.audit(request);

        assertEquals(AuditDecision.MANUAL, response.decision());
        assertEquals(AuditSource.FALLBACK, response.source());
    }
}