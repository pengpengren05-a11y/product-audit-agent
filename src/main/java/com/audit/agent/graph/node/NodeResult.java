package com.audit.agent.graph.node;

/**
 * 节点执行结果。设计成「二元结构」是刻意的：
 * 节点只能表达「继续」或「挂起」，不能直接表达「失败」或「成功」。
 *
 * 为什么这样设计：
 * - 「成功/失败」是业务结论，应该由 FinalDecisionNode 写入 finalDecision
 * - 如果让节点直接返回"失败"，容易演变成节点绕过图引擎改状态，破坏"引擎独占状态机"的边界
 * - 挂起是节点唯一被允许的"控制流干预"，且只影响图执行，不影响业务结论
 *
 * record 适合这里：不可变、只有两个字段、创建后不被修改，
 * 和 AuditState 那种可变上下文是不同性质的数据。
 */
public record NodeResult(boolean interrupted, String interruptReason) {

    /**
     * 节点正常执行完毕，交回引擎继续路由到下一个节点。
     * 注意：这不代表审核通过，只是"本节点没有意见"。
     */
    public static NodeResult proceed() {
        return new NodeResult(false, null);
    }

    /**
     * 节点要求挂起，等待外部（人工）输入后再继续。
     * interruptReason 会进日志，但不进 finalReason——那是业务结论，不能被挂起原因污染。
     */
    public static NodeResult interrupt(String reason) {
        return new NodeResult(true, reason);
    }
}