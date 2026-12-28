package com.audit.agent.config;

import com.audit.agent.graph.edge.EdgeRouter;
import com.audit.agent.graph.engine.AuditGraph;
import com.audit.agent.graph.node.impl.ConfidenceGateNode;
import com.audit.agent.graph.node.impl.FinalDecisionNode;
import com.audit.agent.graph.node.impl.HumanReviewNode;
import com.audit.agent.graph.node.impl.LlmEvaluateNode;
import com.audit.agent.graph.node.impl.RagRetrieveNode;
import com.audit.agent.graph.node.impl.RuleCheckNode;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.model.enums.AuditDecision;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * ConfidenceGate 路由单元测试。
 *
 * 阶段 4 更新：
 * 1. AuditGraphConfig.auditGraph 新增 RagRetrieveNode 参数，
 *    这里同步补上 mock(RagRetrieveNode.class)，保持 7 参数签名一致。
 * 2. 路由条件新增 state.isRagFallback()：
 *    ragFallback / llmFallback / MANUAL / confidence < 阈值 任一命中 -> human_review，
 *    否则 -> final_decision。
 *
 * 做法说明：
 * 直接走 AuditGraphConfig 拿装配后的真实 router，而不是自己重写一遍条件，
 * 这样路由 lambda 写错测试能发现；节点用 mock 占位，router 只读 state 不执行节点。
 */
class ConfidenceGateRouterTest {

    private EdgeRouter router;

    @BeforeEach
    void setUp() {
        AuditGraphConfig config = new AuditGraphConfig();
        AuditGraph graph = config.auditGraph(
                mock(RuleCheckNode.class),
                mock(RagRetrieveNode.class),
                mock(LlmEvaluateNode.class),
                mock(ConfidenceGateNode.class),
                mock(HumanReviewNode.class),
                mock(FinalDecisionNode.class),
                0.75   // 与 yml 默认阈值一致
        );
        router = graph.getRouter("confidence_gate");
    }

    /**
     * 条件 1：ragFallback=true，即使 LLM 返回高置信 PASS 也必须转人工。
     * 阶段 4 新增：RAG 检索降级时不能相信没有法规依据的 LLM 结论。
     */
    @Test
    void ragFallback_shouldRouteToHuman() {
        AuditState state = new AuditState();
        state.setRagFallback(true);
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.PASS);
        state.setLlmConfidence(0.99);

        assertEquals("human_review", router.route(state));
    }

    /**
     * 条件 2：llmFallback=true。模型异常降级时必须转人工。
     */
    @Test
    void llmFallback_shouldRouteToHuman() {
        AuditState state = new AuditState();
        state.setRagFallback(false);
        state.setLlmFallback(true);
        state.setLlmDecision(AuditDecision.PASS);
        state.setLlmConfidence(0.99);

        assertEquals("human_review", router.route(state));
    }

    /**
     * 条件 3：llmDecision=MANUAL。模型主动要求人工时，高置信也不放行。
     */
    @Test
    void manualDecision_shouldRouteToHuman() {
        AuditState state = new AuditState();
        state.setRagFallback(false);
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.MANUAL);
        state.setLlmConfidence(0.99);

        assertEquals("human_review", router.route(state));
    }

    /**
     * 条件 4：confidence < 阈值（0.75）。低置信度转人工。
     */
    @Test
    void lowConfidence_shouldRouteToHuman() {
        AuditState state = new AuditState();
        state.setRagFallback(false);
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.PASS);
        state.setLlmConfidence(0.60);

        assertEquals("human_review", router.route(state));
    }

    /**
     * 边界：confidence 正好等于阈值。
     * 路由条件是 `< threshold` 转人工，等于阈值应放行。
     */
    @Test
    void confidenceAtThreshold_shouldPassGate() {
        AuditState state = new AuditState();
        state.setRagFallback(false);
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.PASS);
        state.setLlmConfidence(0.75);

        assertEquals("final_decision", router.route(state));
    }

    /**
     * 正常放行：高置信 PASS。
     */
    @Test
    void highConfidencePass_shouldRouteToFinal() {
        AuditState state = new AuditState();
        state.setRagFallback(false);
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.PASS);
        state.setLlmConfidence(0.95);

        assertEquals("final_decision", router.route(state));
    }

    /**
     * 高置信 REJECT 也直接放行，不需要人工。
     */
    @Test
    void highConfidenceReject_shouldRouteToFinal() {
        AuditState state = new AuditState();
        state.setRagFallback(false);
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.REJECT);
        state.setLlmConfidence(0.95);

        assertEquals("final_decision", router.route(state));
    }
}