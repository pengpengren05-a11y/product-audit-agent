package com.audit.agent.graph.store;

import com.audit.agent.graph.state.AuditState;

import java.util.Optional;

/**
 * 状态存储抽象。
 *
 * 为什么要抽象接口：
 * 阶段 2 用内存 Map 就够了，但设计上要留出替换空间——
 * 阶段 3 如果要做持久化（DB / Redis），换实现类即可，
 * GraphExecutor 不需要改代码。
 *
 * 用 Optional 而不是返回 null：
 * 调用方（resume）必须处理"找不到"的情况，用 Optional 强制调用方显式选择
 * orElseThrow / orElse，避免忘判空。
 */
public interface StateStore {

    /**
     * 保存/覆盖状态。key 是 traceId。
     * 约定：state 和 traceId 都不能为 null，由实现类校验。
     */
    void save(AuditState state);

    /**
     * 按 traceId 查状态。
     * @return 空 Optional 表示没有该 traceId 的记录（可能未挂起过、或已过期被清理）
     */
    Optional<AuditState> findByTraceId(String traceId);
}