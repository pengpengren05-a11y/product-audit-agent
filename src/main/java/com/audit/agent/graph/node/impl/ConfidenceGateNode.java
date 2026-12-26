package com.audit.agent.graph.node.impl;

import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import org.springframework.stereotype.Component;

/**
 * 置信度闸门节点。
 *
 * 这个节点是「空节点」——execute 直接 proceed，不做任何判断。
 * 那它为什么存在？
 * 1. 让拓扑在图上可见：如果直接把 llm_evaluate 路由到两个不同目标，
 *    路由函数会混在一起（既判断 llm 又判断置信度）。拆成两个节点后，
 *    每个路由函数只关心一件事，可读性更好
 * 2. 给未来留扩展点：如果以后要在闸门处加 metric、加日志采样、加告警，
 *    在这里加比挤进路由函数更容易测
 *
 * 决策本身在哪里做：
 * 在 AuditGraphConfig 里挂在这个节点名下的 EdgeRouter，
 * 根据 llmFallback / llmDecision / llmConfidence 三个条件组合决定去 human_review 还是 final_decision。
 * 为什么不放在节点里：路由函数能看到 state，节点返回的是 NodeResult（只有 proceed/interrupt），
 * 用 NodeResult 表达"两个合法出口"不自然，容易变成节点自己 return interrupt 假装要人工。
 * 保持节点"只写状态"、路由"只读状态做决策"的分离，是这套设计的一致性原则。
 */
@Component
public class ConfidenceGateNode implements AuditNode {

    @Override
    public String name() {
        return "confidence_gate";
    }

    @Override
    public NodeResult execute(AuditState state) {
        // 有意留空：决策在路由函数里
        return NodeResult.proceed();
    }
}