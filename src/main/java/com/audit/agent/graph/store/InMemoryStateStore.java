package com.audit.agent.graph.store;

import com.audit.agent.graph.state.AuditState;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存状态存储，单测和本地无 Redis 模式使用。
 *
 * 边界（阶段 2 已存在，阶段 3 继续保留）：
 * - 重启丢失
 * - 多实例无法共享
 * - 无 TTL / 容量上限
 * 阶段 3 加上 @ConditionalOnProperty 后，只有在 audit.state-store.type=memory 时才装配，
 * 避免和 RedisStateStore 同时存在导致 StateStore 注入歧义。
 */
@Component
@ConditionalOnProperty(name = "audit.state-store.type", havingValue = "memory")
public class InMemoryStateStore implements StateStore {

    private final ConcurrentHashMap<String, AuditState> store = new ConcurrentHashMap<>();

    @Override
    public void save(AuditState state) {
        if (state == null || state.getTraceId() == null || state.getTraceId().isBlank()) {
            throw new IllegalArgumentException("保存状态时 traceId 不能为空");
        }
        store.put(state.getTraceId(), state);
    }

    @Override
    public Optional<AuditState> findByTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(store.get(traceId));
    }
}