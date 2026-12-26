package com.audit.agent.graph.edge;

import com.audit.agent.graph.state.AuditState;

/**
 * 条件路由函数：根据当前 state 决定下一跳节点名。
 *
 * 为什么用函数式接口而不是抽象类：
 * 路由逻辑通常就一行三元表达式，用 lambda 装配在 AuditGraphConfig 里可读性最高，
 * 每个节点的路由紧贴节点定义，不需要为每条边单独建类。
 *
 * 返回值约定：
 * - 返回节点名：引擎继续执行该节点
 * - 返回 "END"：引擎结束本次执行，把 status 置为 COMPLETED
 * - 返回 null 或未注册的节点名：引擎抛 IllegalStateException（属于装配 bug，不是业务异常）
 */
@FunctionalInterface
public interface EdgeRouter {

    String route(AuditState state);
}