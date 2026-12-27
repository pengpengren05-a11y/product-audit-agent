package com.audit.agent.exception;

/**
 * 审核状态冲突异常，映射 HTTP 409 Conflict。
 *
 * 使用场景：
 * 1. resume 抢锁失败：同一个工单正在被其他审核员处理
 * 2. 拿到锁后校验状态不是 SUSPENDED：已被处理过或从未挂起
 *
 * 为什么单独建异常而不是复用 IllegalStateException：
 * 409 和 400 语义不同——409 表示“请求本身合法，但和当前资源状态冲突”，
 * 调用方据此决定是否重试/刷新；400 表示参数不合法，重试无意义。
 */
public class AuditStateConflictException extends RuntimeException {

    public AuditStateConflictException(String message) {
        super(message);
    }
}