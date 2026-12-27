package com.audit.agent.graph.lock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * 解锁：Lua 脚本原子执行「校验值相等再 del」，防止锁过期后被他人抢走、原持有者误删他人锁。
 *
 * 阶段 4：
 * unlock 返回值 0 表示锁已过期或已被他人持有，是“可能存在并发 resume”的唯一信号，
 * 必须 log.warn 留痕，不能静默丢弃。
 */
@Component
@ConditionalOnProperty(
        name = "audit.state-store.type",
        havingValue = "redis",
        matchIfMissing = true
)
public class RedisResumeLock implements ResumeLock {

    private static final Logger log = LoggerFactory.getLogger(RedisResumeLock.class);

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
        // 返回值 1 表示删除成功，0 表示值不匹配（锁已过期或已被他人持有）
        Long result = redisTemplate.execute(
                UNLOCK_SCRIPT, List.of(KEY_PREFIX + traceId), lockValue);
        if (result == null || result == 0L) {
            // 返回 0 是“锁已不在自己手里”的唯一信号，
            // 说明本次持有时间超过 TTL 且可能已被他人重新加锁，
            // 必须留痕，便于排查并发 resume / 双成功问题
            String prefix = lockValue.length() <= 8
                    ? lockValue
                    : lockValue.substring(0, 8);
            log.warn("resume 锁释放失败：锁已过期或已被他人持有，可能存在并发 resume, traceId={}, lockValuePrefix={}",
                    traceId, prefix);
        }
    }
}