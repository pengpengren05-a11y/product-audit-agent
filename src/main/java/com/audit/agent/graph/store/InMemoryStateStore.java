package com.audit.agent.graph.store;

import com.audit.agent.graph.state.AuditState;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存状态存储，单测和本地 memory 模式使用。
 *
 * 阶段 4：
 * - saveIfVersion 使用 synchronized 包住“读版本 -> 比较 -> 更新 -> 写回”，
 *   保证同 JVM 内 CAS 语义。
 * - save() 也加 synchronized，与 saveIfVersion 共用同一把对象锁，
 *   避免初始化/无条件写与 CAS 混用时测试偶发竞态。
 *
 * 边界：
 * - 重启丢失、多实例不共享、无 TTL
 * - 仅用于单测和 memory 模式，不代表生产持久化
 */
@Component
@ConditionalOnProperty(name = "audit.state-store.type", havingValue = "memory")
public class InMemoryStateStore implements StateStore {

    private final ConcurrentHashMap<String, AuditState> store = new ConcurrentHashMap<>();

    @Override
    public synchronized void save(AuditState state) {
        if (state == null || state.getTraceId() == null || state.getTraceId().isBlank()) {
            throw new IllegalArgumentException("保存状态时 traceId 不能为空");
        }
        store.put(state.getTraceId(), state);
    }

    /**
     * 内存版 CAS。
     *
     * 为什么方法加 synchronized：
     * saveIfVersion 是“读版本 - 比较 - 写”三步，必须原子；
     * 不加锁时两个线程可能同时读到旧版本并都写成功。
     * 内存实现只用于单测和 memory 模式，按 traceId 全局锁的代价可以接受。
     */
    @Override
    public synchronized boolean saveIfVersion(AuditState state, long expectedVersion) {
        if (state == null || state.getTraceId() == null || state.getTraceId().isBlank()) {
            throw new IllegalArgumentException("保存状态时 traceId 不能为空");
        }

        AuditState existing = store.get(state.getTraceId());

        if (existing == null) {
            // 持久化侧不存在：只有期望版本为 0 才允许创建，
            // 防止调用方跳过版本号直接写
            if (expectedVersion != 0L) {
                return false;
            }
        } else {
            // 持久化侧存在：当前版本必须严格等于期望版本
            if (existing.getVersion() != expectedVersion) {
                return false;
            }
        }

        // CAS 成功：版本自增，更新时间写入当前时间
        state.setVersion(expectedVersion + 1L);
        state.setUpdatedAtMs(System.currentTimeMillis());
        store.put(state.getTraceId(), state);
        return true;
    }

    @Override
    public Optional<AuditState> findByTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(store.get(traceId));
    }
}