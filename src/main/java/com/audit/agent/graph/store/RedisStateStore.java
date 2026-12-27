package com.audit.agent.graph.store;


import com.audit.agent.graph.state.AuditState;
import com.audit.agent.graph.state.GraphStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Redis 状态存储。
 *
 * 设计选择：
 * 1. StringRedisTemplate + 显式 ObjectMapper，而不是 RedisTemplate<Object,Object>：
 *    默认 JDK 序列化对类名和 serialVersionUID 敏感，改包名/加字段就可能反序列化失败；
 *    显式 JSON 可读、可迁移，配合 @JsonIgnoreProperties 做向前兼容。
 * 2. 用 set(key, value, Duration) 而不是 set + expire 两次调用：
 *    单次 SET EX 保证写入与过期原子，避免写入后进程崩溃导致永不过期。
 * 3. TTL 分级：
 *    - SUSPENDED 7 天：等人工复核，周期长
 *    - COMPLETED / FAILED 24 小时：留排查窗口，过期后自然清理
 *    - 其他 1 小时：RUNNING 正常几秒内结束，1 小时是防进程异常退出后的残留
 */
@Component
@ConditionalOnProperty(
        name = "audit.state-store.type",
        havingValue = "redis",
        matchIfMissing = true
)
public class RedisStateStore implements StateStore {

    private static final String KEY_PREFIX = "audit:state:";
    private static final Duration TTL_SUSPENDED = Duration.ofDays(7);
    private static final Duration TTL_TERMINAL = Duration.ofHours(24);
    private static final Duration TTL_DEFAULT = Duration.ofHours(1);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public RedisStateStore(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void save(AuditState state) {
        if (state == null || state.getTraceId() == null || state.getTraceId().isBlank()) {
            throw new IllegalArgumentException("保存状态时 traceId 不能为空");
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(state);
        } catch (JsonProcessingException e) {
            // 序列化失败属于程序/契约问题，不吞掉，让调用方感知
            throw new IllegalStateException(
                    "AuditState 序列化失败, traceId=" + state.getTraceId(), e);
        }
        redisTemplate.opsForValue().set(key(state.getTraceId()), json, ttlFor(state.getStatus()));
    }

    @Override
    public Optional<AuditState> findByTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return Optional.empty();
        }
        String json = redisTemplate.opsForValue().get(key(traceId));
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(objectMapper.readValue(json, AuditState.class));
        } catch (JsonProcessingException e) {
            // 反序列化失败：可能是 Redis 数据被人为改坏，或版本不兼容。
            // 不返回 empty 假装“不存在”，否则调用方会当成 400 参数问题，
            // 掩盖数据损坏。抛 IllegalStateException（500），让运维可见
            throw new IllegalStateException(
                    "Redis 中状态反序列化失败, traceId=" + traceId, e);
        }
    }

    private String key(String traceId) {
        return KEY_PREFIX + traceId;
    }

    private Duration ttlFor(GraphStatus status) {
        if (status == GraphStatus.SUSPENDED) {
            return TTL_SUSPENDED;
        }
        if (status == GraphStatus.COMPLETED || status == GraphStatus.FAILED) {
            return TTL_TERMINAL;
        }
        return TTL_DEFAULT;
    }
}