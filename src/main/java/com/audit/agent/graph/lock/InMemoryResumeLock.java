package com.audit.agent.graph.lock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存版 resume 锁，单测和本地内存模式使用。
 *
 * 并发语义与 Redis 版一致：
 * - tryLock 用 ConcurrentHashMap.putIfAbsent 原子抢占
 * - unlock 用 ConcurrentHashMap.remove(key, value)，值相等才删，
 *   对应 Redis Lua 的“校验值相等再 del”
 *
 * 与 Redis 版的差异（明确边界）：
 * - 不实现 TTL：内存版无过期清理，进程重启即清空。
 *   单测里不需要过期语义，加 TTL 反而引入时间依赖让测试不稳定。
 * - 只在本 JVM 内有效，不跨实例。
 */
@Component
@ConditionalOnProperty(name = "audit.state-store.type", havingValue = "memory")
public class InMemoryResumeLock implements ResumeLock {

    private final ConcurrentHashMap<String, String> locks = new ConcurrentHashMap<>();

    @Override
    public String tryLock(String traceId, long ttlSeconds) {
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId 不能为空");
        }
        String lockValue = UUID.randomUUID().toString();
        // putIfAbsent 原子：只有 key 不存在时才写入，返回 null 表示抢锁成功
        String existing = locks.putIfAbsent(traceId, lockValue);
        return existing == null ? lockValue : null;
    }

    @Override
    public void unlock(String traceId, String lockValue) {
        if (traceId == null || traceId.isBlank() || lockValue == null) {
            return;
        }
        // remove(key, value) 只有当前值与 lockValue 相等才删除，原子操作
        locks.remove(traceId, lockValue);
    }
}