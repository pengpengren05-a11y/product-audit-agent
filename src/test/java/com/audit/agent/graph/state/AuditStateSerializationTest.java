package com.audit.agent.graph.state;

import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;
import com.audit.agent.rag.model.RegulationChunk;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditStateSerializationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void suspendedState_roundTrip_preservesAllFields() throws Exception {
        AuditState original = new AuditState();
        original.setTraceId("trace-suspended");
        original.setProductId("p1");
        original.setTitle("纯棉短袖");
        original.setDescription("舒适透气");
        original.setCategory("服装");
        original.setPrice(59.0);
        original.setRuleBlocked(false);
        original.setHitWords(List.of());
        original.setLlmDecision(AuditDecision.PASS);
        original.setLlmConfidence(0.60);
        original.setLlmReason("置信度不足");
        original.setLlmFallback(false);
        original.setHumanDecision(null);
        original.setHumanComment(null);
        original.setReviewerId(null);
        original.setFinalDecision(null);
        original.setFinalSource(null);
        original.setFinalReason(null);
        original.setCurrentNode("human_review");
        original.setStatus(GraphStatus.SUSPENDED);
        original.setExecutionPath(List.of("rule_check", "llm_evaluate",
                "confidence_gate", "human_review"));
        original.setStartTimeMs(1700000000000L);

        String json = objectMapper.writeValueAsString(original);
        AuditState restored = objectMapper.readValue(json, AuditState.class);

        assertEquals(original.getTraceId(), restored.getTraceId());
        assertEquals(original.getProductId(), restored.getProductId());
        assertEquals(original.getTitle(), restored.getTitle());
        assertEquals(original.getDescription(), restored.getDescription());
        assertEquals(original.getCategory(), restored.getCategory());
        assertEquals(original.getPrice(), restored.getPrice());
        assertEquals(original.isRuleBlocked(), restored.isRuleBlocked());
        assertEquals(original.getHitWords(), restored.getHitWords());
        assertEquals(original.getLlmDecision(), restored.getLlmDecision());
        assertEquals(original.getLlmConfidence(), restored.getLlmConfidence());
        assertEquals(original.getLlmReason(), restored.getLlmReason());
        assertEquals(original.isLlmFallback(), restored.isLlmFallback());
        assertNull(restored.getHumanDecision());
        assertNull(restored.getHumanComment());
        assertNull(restored.getReviewerId());
        assertNull(restored.getFinalDecision());
        assertNull(restored.getFinalSource());
        assertNull(restored.getFinalReason());
        assertEquals(original.getCurrentNode(), restored.getCurrentNode());
        assertEquals(original.getStatus(), restored.getStatus());
        assertEquals(original.getExecutionPath(), restored.getExecutionPath());
        assertEquals(original.getStartTimeMs(), restored.getStartTimeMs());
    }

    @Test
    void completedState_roundTrip_preservesAllFields() throws Exception {
        AuditState original = new AuditState();
        original.setTraceId("trace-completed");
        original.setProductId("p2");
        original.setTitle("普通商品");
        original.setDescription("普通描述");
        original.setCategory("日用");
        original.setPrice(19.9);
        original.setRuleBlocked(false);
        original.setHitWords(List.of());
        original.setLlmDecision(AuditDecision.MANUAL);
        original.setLlmConfidence(0.4);
        original.setLlmReason("不确定");
        original.setLlmFallback(true);
        original.setHumanDecision(AuditDecision.PASS);
        original.setHumanComment("人工通过");
        original.setReviewerId("reviewer-1");
        original.setFinalDecision(AuditDecision.PASS);
        original.setFinalSource(AuditSource.FALLBACK);
        original.setFinalReason("人工通过");
        original.setCurrentNode("final_decision");
        original.setStatus(GraphStatus.COMPLETED);
        original.setExecutionPath(List.of("rule_check", "llm_evaluate",
                "confidence_gate", "human_review", "final_decision"));
        original.setStartTimeMs(1700000001000L);

        String json = objectMapper.writeValueAsString(original);
        AuditState restored = objectMapper.readValue(json, AuditState.class);

        assertEquals(original.getTraceId(), restored.getTraceId());
        assertEquals(original.getLlmDecision(), restored.getLlmDecision());
        assertEquals(original.isLlmFallback(), restored.isLlmFallback());
        assertEquals(original.getHumanDecision(), restored.getHumanDecision());
        assertEquals(original.getHumanComment(), restored.getHumanComment());
        assertEquals(original.getReviewerId(), restored.getReviewerId());
        assertEquals(original.getFinalDecision(), restored.getFinalDecision());
        assertEquals(original.getFinalSource(), restored.getFinalSource());
        assertEquals(original.getFinalReason(), restored.getFinalReason());
        assertEquals(original.getStatus(), restored.getStatus());
        assertEquals(original.getExecutionPath(), restored.getExecutionPath());
        assertEquals(original.getStartTimeMs(), restored.getStartTimeMs());
    }

    @Test
    void unknownField_shouldBeIgnored() throws Exception {
        String jsonWithExtraField = """
                {
                  "traceId": "trace-extra",
                  "status": "COMPLETED",
                  "someFutureField": "ignored-value"
                }
                """;
        AuditState restored = objectMapper.readValue(jsonWithExtraField, AuditState.class);
        assertEquals("trace-extra", restored.getTraceId());
        assertEquals(GraphStatus.COMPLETED, restored.getStatus());
        assertTrue(restored.getHitWords().isEmpty());
        assertTrue(restored.getExecutionPath().isEmpty());
    }

    /**
     * 阶段 4：验证 ruleVersion / retrievedRules / citedRuleIds / ragFallback 往返一致。
     */
    @Test
    void phase4RagFields_shouldRoundTrip() throws Exception {
        AuditState original = new AuditState();
        original.setTraceId("trace-rag");
        original.setStatus(GraphStatus.SUSPENDED);
        original.setRuleVersion("v2026.1");
        original.setRetrievedRules(List.of(
                new RegulationChunk("AD_LAW_09_03",
                        "《中华人民共和国广告法》第九条第（三）项",
                        "通用",
                        "广告不得使用国家级、最高级、最佳等绝对化用语。",
                        "v2026.1")
        ));
        original.setCitedRuleIds(List.of("AD_LAW_09_03"));
        original.setRagFallback(false);

        String json = objectMapper.writeValueAsString(original);
        AuditState restored = objectMapper.readValue(json, AuditState.class);

        assertEquals("v2026.1", restored.getRuleVersion());
        assertEquals(1, restored.getRetrievedRules().size());
        assertEquals("AD_LAW_09_03", restored.getRetrievedRules().get(0).ruleId());
        assertEquals(List.of("AD_LAW_09_03"), restored.getCitedRuleIds());
        assertEquals(false, restored.isRagFallback());
    }
}