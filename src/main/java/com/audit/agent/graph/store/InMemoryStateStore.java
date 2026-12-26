package com.audit.agent.graph.store;

import com.audit.agent.graph.state.AuditState;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 阶段 2 的内存实现，仅用于挂起/恢复演示。
 *
 * 明确的边界（不要误解）：
 * - 应用重启后数据丢失，resume 会返回"未找到 traceId"
 * - 多实例部署时，实例 A 挂起的任务在实例 B 上 resume 会失败（没有共享存储）
 * - 没有 TTL / 容量上限，长期运行会内存增长
 * 这三点都不是 bug，是阶段 2 MVP 的预期边界，生产前必须换持久化实现。
 *
 * 用 ConcurrentHashMap 而不是 HashMap：
 * 虽然阶段 2 单体场景下并发量不大，但 Spring 单例 Bean 会被多请求线程共享，
 * 用 HashMap 可能触发 resize 时的数据丢失或死循环（JDK 8+ 是丢失）。
 */
@Component
public class InMemoryStateStore implements StateStore {

    private final ConcurrentHashMap<String, AuditState> store = new ConcurrentHashMap<>();

    @Override
    public void save(AuditState state) {
        // 防御：traceId 是 Map 的 key，为空会导致整个状态无法找回，属于调用方 bug，早失败早暴露
        if (state == null || state.getTraceId() == null || state.getTraceId().isBlank()) {
            throw new IllegalArgumentException("保存状态时 traceId 不能为空");
        }
        store.put(state.getTraceId(), state);
    }

    @Override
    public Optional<AuditState> findByTraceId(String traceId) {
        // 空 traceId 直接返回空 Optional，而不是抛异常：
        // 这里的调用语义是"查询一个可能不存在的 key"，不属于非法参数场景
        if (traceId == null || traceId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(store.get(traceId));
    }
}