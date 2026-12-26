package com.audit.agent.model.response;

import com.audit.agent.graph.state.AuditState;
import com.audit.agent.graph.state.GraphStatus;
import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;

import java.util.List;

/**
 * 商品审核响应。
 *
 * 阶段 2 变更：
 * 1. 新增 status（GraphStatus）——告诉调用方是"跑完了"还是"挂起等人工"
 * 2. 新增 executionPath——执行轨迹，排查和演示用
 * 3. 保留所有阶段 1 字段，保证阶段 1 的测试和调用方不受破坏
 *
 * 关于字段可空性：
 * - SUSPENDED 状态下 finalDecision / finalSource / finalReason 均为 null，
 *   这是语义正确的——人工还没结论，不该伪造默认值
 * - 调用方需要根据 status 决定如何展示，不要假设 finalDecision 一定非空
 */
public record ProductAuditResponse(
        String traceId,
        AuditDecision decision,
        AuditSource source,
        List<String> hitWords,
        String reason,
        long costTimeMs,
        GraphStatus status,
        List<String> executionPath
) {

    /**
     * 工厂方法，从 AuditState 构造响应。
     * 放静态工厂而不是构造器，是为了让 Service 不需要拼 8 个参数，
     * 也把"从 state 到 response 的字段映射"集中在一处，改起来只改这一个地方。
     */
    public static ProductAuditResponse from(AuditState state, long costTimeMs) {
        return new ProductAuditResponse(
                state.getTraceId(),
                state.getFinalDecision(),
                state.getFinalSource(),
                // 防御 null 拷贝，避免外部修改 state 里的集合影响已返回的 response
                state.getHitWords() == null ? List.of() : List.copyOf(state.getHitWords()),
                state.getFinalReason(),
                costTimeMs,
                state.getStatus(),
                state.getExecutionPath() == null ? List.of() : List.copyOf(state.getExecutionPath())
        );
    }
}