package com.audit.agent.graph.store;

import com.audit.agent.graph.state.AuditState;

import java.util.Optional;

/**
 * 状态存储抽象。
 *
 * 阶段 3 只有无条件 save。
 * 阶段 4 增加 saveIfVersion 作为乐观锁写入入口：
 * - 分布式锁只降低并发冲突概率，锁 TTL 过期后仍可能双写
 * - 正确性必须由持久化侧的版本 CAS 保证
 * - 任何状态推进后的写回都应走 saveIfVersion，不能再无条件覆盖
 */
public interface StateStore {

    /**
     * 无条件保存/覆盖。保留用于初始化、无并发路径或兼容旧调用。
     * 新代码的状态推进应优先使用 saveIfVersion。
     */
    void save(AuditState state);

    /**
     * 按版本号 CAS 保存。
     *
     * 语义：
     * - 持久化侧当前版本等于 expectedVersion 时才写入并返回 true
     * - 成功后 state.version 会被更新为 expectedVersion + 1
     * - 成功后 state.updatedAtMs 会被更新为当前时间
     * - 版本不匹配返回 false，调用方必须终止本次推进并返回 409，
     *   严禁重试覆盖或静默忽略
     *
     * 首次创建：
     * - 持久化侧不存在该 traceId 时，只有 expectedVersion == 0 才允许创建
     * - 不存在且 expectedVersion != 0 返回 false，防止凭空跳过版本
     *
     * @param state 待保存状态，traceId 必填
     * @param expectedVersion 调用方读取到的当前版本号
     * @return true 表示 CAS 成功；false 表示版本冲突或状态不存在且期望非 0
     */
    boolean saveIfVersion(AuditState state, long expectedVersion);

    Optional<AuditState> findByTraceId(String traceId);
}