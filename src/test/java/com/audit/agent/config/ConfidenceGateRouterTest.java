package com.audit.agent.config;

import com.audit.agent.graph.edge.EdgeRouter;
import com.audit.agent.graph.engine.AuditGraph;
import com.audit.agent.graph.node.impl.ConfidenceGateNode;
import com.audit.agent.graph.node.impl.FinalDecisionNode;
import com.audit.agent.graph.node.impl.HumanReviewNode;
import com.audit.agent.graph.node.impl.LlmEvaluateNode;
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
 * 为什么测"装配后的 router"而不是重写一遍 lambda：
 * 如果直接写一个 lambda 复述三条件，测的是测试里的逻辑不是生产逻辑，
 * 装配错了测不出来。走 AuditGraphConfig 拿 router，被测的是真实装配。
 *
 * 节点用 mock 占位：router 只读 state，不执行节点，节点实例内容无关紧要。
 */
class ConfidenceGateRouterTest {

    private EdgeRouter router;

    @BeforeEach
    void setUp() {
        AuditGraphConfig config = new AuditGraphConfig();
        AuditGraph graph = config.auditGraph(
                mock(RuleCheckNode.class),
                mock(LlmEvaluateNode.class),
                mock(ConfidenceGateNode.class),
                mock(HumanReviewNode.class),
                mock(FinalDecisionNode.class),
                0.75   // 与 yml 默认值一致
        );
        router = graph.getRouter("confidence_gate");
    }

    /**
     * 条件 1：llmFallback=true。无论其他字段是什么，必须转人工。
     * 覆盖"模型异常降级"的场景（阶段 1 场景 4 的路由落点）。
     */
    @Test
    void fallback_shouldRouteToHuman() {
        AuditState state = new AuditState();
        state.setLlmFallback(true);
        state.setLlmDecision(AuditDecision.PASS);   // 故意设为 PASS
        state.setLlmConfidence(0.99);               // 故意设高置信

        // 即使 decision 和 confidence 看起来"正常"，fallback 优先级最高，必须拦
        assertEquals("human_review", router.route(state));
    }

    /**
     * 条件 2：llmDecision=MANUAL。
     * 模型主动要求人工时，即便 confidence 很高也不能放行。
     */
    @Test
    void manualDecision_shouldRouteToHuman() {
        AuditState state = new AuditState();
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.MANUAL);
        state.setLlmConfidence(0.99);

        assertEquals("human_review", router.route(state));
    }

    /**
     * 条件 3：confidence < 阈值（0.75）。
     * 覆盖阶段 1 场景 3——但注意语义变化：
     * 阶段 1 是"代码层覆写为 MANUAL"，阶段 2 是"路由到 human_review"，
     * 这条测试断言的是后者。
     */
    @Test
    void lowConfidence_shouldRouteToHuman() {
        AuditState state = new AuditState();
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.PASS);
        state.setLlmConfidence(0.60);

        assertEquals("human_review", router.route(state));
    }

    /**
     * 边界：confidence 正好等于阈值。阶段 2 的条件是 `< threshold` 转人工，
     * 等于阈值放行——和阶段 1 Service 的 `< confidenceThreshold` 保持一致。
     */
    @Test
    void confidenceAtThreshold_shouldPassGate() {
        AuditState state = new AuditState();
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.PASS);
        state.setLlmConfidence(0.75);

        assertEquals("final_decision", router.route(state));
    }

    /**
     * 正常放行：高置信 PASS。覆盖阶段 1 场景 2 的路由部分。
     */
    @Test
    void highConfidencePass_shouldRouteToFinal() {
        AuditState state = new AuditState();
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.PASS);
        state.setLlmConfidence(0.95);

        assertEquals("final_decision", router.route(state));
    }

    /**
     * 高置信 REJECT 也直接放行到 final_decision。
     * 不需要人工——模型有高置信给出 REJECT，直接拒掉即可。
     * 这条是"防止误判"的边界：不要因为 decision 不是 PASS 就无脑转人工。
     */
    @Test
    void highConfidenceReject_shouldRouteToFinal() {
        AuditState state = new AuditState();
        state.setLlmFallback(false);
        state.setLlmDecision(AuditDecision.REJECT);
        state.setLlmConfidence(0.95);

        assertEquals("final_decision", router.route(state));
    }
}