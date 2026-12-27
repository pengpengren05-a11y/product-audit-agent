package com.audit.agent.graph.lock;

/**
 * resume 分布式锁。
 *
 * 语义约定：
 * - tryLock 成功返回唯一 lockValue（不是 boolean），unlock 时必须带回同一个值。
 *   这样解锁时可以校验“锁还是不是我的”，防止超时后被别人抢走后误删他人锁。
 * - tryLock 失败返回 null，调用方应立刻抛 409，不要自旋等待：
 *   审核场景重复提交应该明确拒绝，而不是排队。
 * - ttlSeconds 是锁的自动过期时间，防止持有者崩溃后死锁。
 *   正常路径必须在 finally 里 unlock，TTL 是兜底不是主路径。
 */
public interface ResumeLock {

    /**
     * 尝试抢锁。
     * @return 成功返回 lockValue；失败返回 null
     */
    String tryLock(String traceId, long ttlSeconds);

    /**
     * 释放锁。只有当前锁值等于 lockValue 时才删除，
     * 防止锁过期后被其他线程/实例重新持有，原持有者误删。
     */
    void unlock(String traceId, String lockValue);
}