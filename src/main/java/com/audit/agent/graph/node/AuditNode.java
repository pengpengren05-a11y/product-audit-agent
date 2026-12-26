package com.audit.agent.graph.node;

import com.audit.agent.graph.state.AuditState;

/**
 * 图节点抽象。所有节点都是无状态的 Spring Bean，
 * 执行时的全部上下文都从入参 state 来、往 state 写。
 *
 * 重要约束：
 * - 节点不能修改 state.status（那是引擎独占）
 * - 节点不能修改 state.currentNode（引擎在执行前后自己维护）
 * - 节点只能写自己的产物字段（比如 RuleCheckNode 只写 ruleBlocked/hitWords）
 * - 节点异常必须自己捕获（Fail-Safe），不能指望引擎兜底抛 500
 */
public interface AuditNode {

    /**
     * 节点名。必须与 AuditGraphConfig 里 Map 的 key 一致，
     * 不一致会导致路由时"找不到节点"抛 IllegalStateException。
     */
    String name();

    /**
     * 执行节点逻辑。
     * @return proceed() 表示继续；interrupt(reason) 表示挂起
     */
    NodeResult execute(AuditState state);
}