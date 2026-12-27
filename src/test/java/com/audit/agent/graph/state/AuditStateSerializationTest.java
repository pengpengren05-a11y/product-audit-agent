package com.audit.agent.graph.state;

import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AuditState JSON 往返序列化测试。
 *
 * 用纯 ObjectMapper，不启动 Spring，不依赖 Redis：
 * 测的是序列化契约本身——字段是否都能写出、读回、null 枚举是否正常。
 *
 * 覆盖两个关键状态：
 * - SUSPENDED：humanDecision / finalDecision / finalSource / finalReason 为 null，
 *   模拟挂起时大量字段为空的情况，最容易暴露 null 处理问题
 * - COMPLETED：所有终审字段有值，模拟完整走完的工单
 */
class AuditStateSerializationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * SUSPENDED 状态往返：重点验证 null 枚举字段不报错、读回仍为 null。
     */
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

        // 挂起时人工和终审字段都为空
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

    /**
     * COMPLETED 状态往返：所有终审字段非空，验证枚举和 reason 完整保留。
     */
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

    /**
     * 未知字段兼容：模拟未来版本新增字段后，旧代码反序列化不报错。
     * 这是 @JsonIgnoreProperties(ignoreUnknown = true) 的直接验证。
     */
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
        // 集合字段缺失时 setter 防御生效，读回是空列表而不是 null
        assertTrue(restored.getHitWords().isEmpty());
        assertTrue(restored.getExecutionPath().isEmpty());
    }
}