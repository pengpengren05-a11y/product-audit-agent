package com.audit.agent.graph.lock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Redis 分布式 resume 锁。
 *
 * 加锁：SET key value NX EX ttlSeconds，单条命令原子完成“不存在才设置 + 过期时间”。
 * 解锁：必须用 Lua 脚本原子执行「校验值相等再 del」。
 *   - 如果分两步 GET 再 DEL，中间锁可能过期并被别人抢走，导致误删他人锁。
 *   - Lua 在 Redis 服务端单线程执行，天然原子。
 */
@Component
@ConditionalOnProperty(
        name = "audit.state-store.type",
        havingValue = "redis",
        matchIfMissing = true
)
public class RedisResumeLock implements ResumeLock {

    private static final String KEY_PREFIX = "audit:lock:resume:";

    /**
     * 解锁脚本：
     * 如果当前 key 的值等于传入的 lockValue，则删除并返回 1；否则返回 0。
     * ARGV[1] 是调用方持有的 lockValue。
     */
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then " +
                    "return redis.call('del', KEYS[1]) " +
                    "else return 0 end",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;

    public RedisResumeLock(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public String tryLock(String traceId, long ttlSeconds) {
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId 不能为空");
        }
        if (ttlSeconds <= 0) {
            throw new IllegalArgumentException("ttlSeconds 必须大于 0");
        }
        String key = KEY_PREFIX + traceId;
        String lockValue = UUID.randomUUID().toString();
        // setIfAbsent(key, value, duration) 对应 Redis 的 SET key value NX EX duration
        Boolean success = redisTemplate.opsForValue()
                .setIfAbsent(key, lockValue, Duration.ofSeconds(ttlSeconds));
        return Boolean.TRUE.equals(success) ? lockValue : null;
    }

    @Override
    public void unlock(String traceId, String lockValue) {
        if (traceId == null || traceId.isBlank() || lockValue == null) {
            return;
        }
        // execute(script, keys, args...) 会原子执行脚本；
        // 返回值 1 表示删除成功，0 表示值不匹配（锁已不是自己的）
        redisTemplate.execute(UNLOCK_SCRIPT, List.of(KEY_PREFIX + traceId), lockValue);
    }
}