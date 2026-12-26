package com.audit.agent.graph.state;

/**
 * 图执行状态。
 *
 * 边界说明（重要）：
 * 这是「图跑到哪了」的元数据，不是「业务审核结论」。
 * COMPLETED 只代表图执行完毕，不代表审核 PASS；
 * 真正的业务结论在 AuditState.finalDecision 里。
 *
 * 状态流转方向（由 GraphExecutor 控制，节点不能自己改）：
 * RUNNING --interrupt--> SUSPENDED --resume--> RUNNING --> COMPLETED
 * RUNNING --MAX_STEPS 超限--> FAILED
 */
public enum GraphStatus {
    /** 图正在执行中 */
    RUNNING,
    /** 遇到 interrupt 挂起，等待人工介入后 resume */
    SUSPENDED,
    /** 图正常跑到 END，业务结论已写入 finalDecision */
    COMPLETED,
    /** 图执行异常（如超步数），属于引擎级失败，不是业务失败 */
    FAILED
}