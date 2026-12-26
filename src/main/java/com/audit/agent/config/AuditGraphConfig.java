package com.audit.agent.config;

import com.audit.agent.graph.edge.EdgeRouter;
import com.audit.agent.graph.engine.AuditGraph;
import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.impl.ConfidenceGateNode;
import com.audit.agent.graph.node.impl.FinalDecisionNode;
import com.audit.agent.graph.node.impl.HumanReviewNode;
import com.audit.agent.graph.node.impl.LlmEvaluateNode;
import com.audit.agent.graph.node.impl.RuleCheckNode;
import com.audit.agent.model.enums.AuditDecision;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

/**
 * 图装配配置。节点拓扑和条件路由都在这里，节点实现类本身不含路由逻辑。
 *
 * 设计约定：
 * - 节点 Map 的 key 必须和节点 name() 返回值一致，否则路由返回字符串匹配不上
 * - 每个节点必须在 routers 里有对应条目（终态节点除外，但当前拓扑 final_decision 也有 END 路由）
 * - 路由函数是纯函数（只读 state，不修改），避免路由时有副作用难以排查
 */
@Configuration
public class AuditGraphConfig {

    @Bean
    public AuditGraph auditGraph(RuleCheckNode ruleCheckNode,
                                 LlmEvaluateNode llmEvaluateNode,
                                 ConfidenceGateNode confidenceGateNode,
                                 HumanReviewNode humanReviewNode,
                                 FinalDecisionNode finalDecisionNode,
                                 // 从 yml 注入阈值，和阶段 1 的 Service 用同一个配置项，
                                 // 改一处即生效，避免两处阈值不一致导致语义漂移
                                 @Value("${audit.llm.confidence-threshold:0.75}")
                                 double confidenceThreshold) {

        // 节点注册表。key 必须和节点的 name() 一致
        Map<String, AuditNode> nodes = Map.of(
                "rule_check", ruleCheckNode,
                "llm_evaluate", llmEvaluateNode,
                "confidence_gate", confidenceGateNode,
                "human_review", humanReviewNode,
                "final_decision", finalDecisionNode
        );

        Map<String, EdgeRouter> routers = Map.of(
                // rule_check 的路由：
                // 命中 -> final_decision（Fail-Fast 短路，跳过 LLM）
                // 未命中 -> llm_evaluate
                "rule_check", state -> state.isRuleBlocked()
                        ? "final_decision" : "llm_evaluate",

                // llm_evaluate 无分支：无论正常还是降级都进 confidence_gate，
                // 由 confidence_gate 统一判断是否要人工
                "llm_evaluate", state -> "confidence_gate",

                // confidence_gate 的核心三条件：
                // 1. llmFallback=true（异常降级，最优先）
                // 2. llmDecision=MANUAL（模型主动要求人工）
                // 3. llmConfidence < threshold（置信度不足）
                // 任一命中 -> human_review；否则 -> final_decision
                // 用 || 短路，先判断最明确的信号，逻辑上是"任一条件成立即转人工"
                "confidence_gate", state -> (
                        state.isLlmFallback()
                                || state.getLlmDecision() == AuditDecision.MANUAL
                                || state.getLlmConfidence() < confidenceThreshold)
                        ? "human_review" : "final_decision",

                // human_review 后无论是首次挂起还是 resume 后放行，
                // 下一跳都是 final_decision。挂起时不会走到这里（interrupt 直接 return），
                // 只有 resume 后 HumanReviewNode 返回 proceed 才会触发这个路由
                "human_review", state -> "final_decision",

                // 终审完毕，图结束
                "final_decision", state -> "END"
        );

        // 入口固定为 rule_check：所有商品审核必须先过规则初筛
        return new AuditGraph("rule_check", nodes, routers);
    }
}