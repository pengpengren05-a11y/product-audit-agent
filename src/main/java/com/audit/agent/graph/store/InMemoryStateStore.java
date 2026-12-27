package com.audit.agent.graph.store;

import com.audit.agent.graph.state.AuditState;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存状态存储，单测和本地 memory 模式使用。
 *
 * 阶段 4 修正：
 * - findByTraceId 返回深拷贝，save/saveIfVersion 存深拷贝。
 *   原因：如果 findByTraceId 返回存储中的同一对象引用，
 *   GraphExecutor 里 state.getVersion() 永远等于存储侧版本，
 *   saveIfVersion(state, expectedVersion) 会无条件成功，
 *   内存模式下的 CAS 就变成装饰性的，并发测试实际只验证了锁。
 * - save / saveIfVersion 继续 synchronized，保证同 JVM 内 CAS 原子。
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
        store.put(state.getTraceId(), copy(state));
    }

    @Override
    public synchronized boolean saveIfVersion(AuditState state, long expectedVersion) {
        if (state == null || state.getTraceId() == null || state.getTraceId().isBlank()) {
            throw new IllegalArgumentException("保存状态时 traceId 不能为空");
        }

        AuditState existing = store.get(state.getTraceId());

        if (existing == null) {
            if (expectedVersion != 0L) {
                return false;
            }
        } else {
            if (existing.getVersion() != expectedVersion) {
                return false;
            }
        }

        state.setVersion(expectedVersion + 1L);
        state.setUpdatedAtMs(System.currentTimeMillis());
        store.put(state.getTraceId(), copy(state));
        return true;
    }

    @Override
    public synchronized Optional<AuditState> findByTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return Optional.empty();
        }
        AuditState existing = store.get(traceId);
        return existing == null ? Optional.empty() : Optional.of(copy(existing));
    }

    /**
     * 深拷贝 AuditState。
     * 不能只复制 version：GraphExecutor 和节点会读写 humanDecision、hitWords、
     * executionPath 等字段，浅拷贝会导致内存模式和真实存储语义不一致。
     */
    private AuditState copy(AuditState src) {
        AuditState dst = new AuditState();
        dst.setTraceId(src.getTraceId());
        dst.setProductId(src.getProductId());
        dst.setTitle(src.getTitle());
        dst.setDescription(src.getDescription());
        dst.setCategory(src.getCategory());
        dst.setPrice(src.getPrice());
        dst.setRuleBlocked(src.isRuleBlocked());
        dst.setHitWords(src.getHitWords() == null ? new ArrayList<>() : new ArrayList<>(src.getHitWords()));
        dst.setLlmDecision(src.getLlmDecision());
        dst.setLlmConfidence(src.getLlmConfidence());
        dst.setLlmReason(src.getLlmReason());
        dst.setLlmFallback(src.isLlmFallback());
        dst.setHumanDecision(src.getHumanDecision());
        dst.setHumanComment(src.getHumanComment());
        dst.setReviewerId(src.getReviewerId());
        dst.setFinalDecision(src.getFinalDecision());
        dst.setFinalSource(src.getFinalSource());
        dst.setFinalReason(src.getFinalReason());
        dst.setCurrentNode(src.getCurrentNode());
        dst.setStatus(src.getStatus());
        dst.setExecutionPath(src.getExecutionPath() == null
                ? new ArrayList<>() : new ArrayList<>(src.getExecutionPath()));
        dst.setStartTimeMs(src.getStartTimeMs());
        dst.setVersion(src.getVersion());
        dst.setUpdatedAtMs(src.getUpdatedAtMs());
        return dst;
    }
}