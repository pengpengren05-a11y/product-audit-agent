package com.audit.agent.config;

import com.audit.agent.graph.edge.EdgeRouter;
import com.audit.agent.graph.engine.AuditGraph;
import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.impl.ConfidenceGateNode;
import com.audit.agent.graph.node.impl.FinalDecisionNode;
import com.audit.agent.graph.node.impl.HumanReviewNode;
import com.audit.agent.graph.node.impl.LlmEvaluateNode;
import com.audit.agent.graph.node.impl.RagRetrieveNode;
import com.audit.agent.graph.node.impl.RuleCheckNode;
import com.audit.agent.model.enums.AuditDecision;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

/**
 * 图装配配置。
 * 阶段 4 拓扑：rule_check -> rag_retrieve -> llm_evaluate -> confidence_gate ...
 */
@Configuration
public class AuditGraphConfig {

    @Bean
    public AuditGraph auditGraph(RuleCheckNode ruleCheckNode,
                                 RagRetrieveNode ragRetrieveNode,
                                 LlmEvaluateNode llmEvaluateNode,
                                 ConfidenceGateNode confidenceGateNode,
                                 HumanReviewNode humanReviewNode,
                                 FinalDecisionNode finalDecisionNode,
                                 @Value("${audit.llm.confidence-threshold:0.75}")
                                 double confidenceThreshold) {

        Map<String, AuditNode> nodes = Map.of(
                "rule_check", ruleCheckNode,
                "rag_retrieve", ragRetrieveNode,
                "llm_evaluate", llmEvaluateNode,
                "confidence_gate", confidenceGateNode,
                "human_review", humanReviewNode,
                "final_decision", finalDecisionNode
        );

        Map<String, EdgeRouter> routers = Map.of(
                "rule_check", state -> state.isRuleBlocked()
                        ? "final_decision" : "rag_retrieve",
                "rag_retrieve", state -> "llm_evaluate",
                "llm_evaluate", state -> "confidence_gate",
                "confidence_gate", state -> (
                        state.isRagFallback()
                                || state.isLlmFallback()
                                || state.getLlmDecision() == AuditDecision.MANUAL
                                || state.getLlmConfidence() < confidenceThreshold)
                        ? "human_review" : "final_decision",
                "human_review", state -> "final_decision",
                "final_decision", state -> "END"
        );

        return new AuditGraph("rule_check", nodes, routers);
    }
}