package com.audit.agent.graph.engine;

import com.audit.agent.exception.AuditStateConflictException;
import com.audit.agent.graph.edge.EdgeRouter;
import com.audit.agent.graph.lock.InMemoryResumeLock;
import com.audit.agent.graph.lock.ResumeLock;
import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.graph.state.GraphStatus;
import com.audit.agent.graph.store.StateStore;
import com.audit.agent.model.enums.AuditDecision;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;

/**
 * 轻量图执行器（阶段 4：状态写入全部走版本 CAS）。
 *
 * 边界：
 * - MAX_STEPS 只防图死循环，不是业务重试上限
 * - 引擎独占修改 status / currentNode / executionPath / startTimeMs
 * - 节点异常由节点自己捕获（Fail-Safe），引擎不兜底业务异常
 * - resume 并发保护：分布式锁降低冲突概率，CAS 保证正确性
 * - CAS 失败立即以 409 终止，禁止重试覆盖
 */
@Component
public class GraphExecutor {

    private static final int MAX_STEPS = 10;
    private static final String END = "END";

    /**
     * resume 锁超时：15 秒。
     * 选值依据：resume 只做一次状态读取 + 一次节点推进 + 一次保存，
     * 正常远小于 15 秒；15 秒是给 Redis 抖动和 GC 留余量。
     * 如果持有者崩溃，15 秒后锁自动过期，避免永久死锁。
     * 注意：锁过期不等于安全，正确性由 saveIfVersion 的版本 CAS 保证。
     */
    private static final long RESUME_LOCK_TTL_SECONDS = 15L;

    private final AuditGraph graph;
    private final StateStore stateStore;
    private final ResumeLock resumeLock;

    /**
     * Spring 注入用构造器。
     *
     * @Autowired 显式标注：类里有多个构造器时，Spring 需要它来消除歧义。
     */
    @Autowired
    public GraphExecutor(AuditGraph graph, StateStore stateStore, ResumeLock resumeLock) {
        this.graph = graph;
        this.stateStore = stateStore;
        this.resumeLock = resumeLock;
    }

    /**
     * 兼容构造器：供阶段 2 单测和非 Spring 环境使用。
     *
     * 内部用 InMemoryResumeLock，提供进程内并发保护但不跨实例。
     * 阶段 2 的 GraphExecutorTest 用的是这个构造器，不用改。
     */
    public GraphExecutor(AuditGraph graph, StateStore stateStore) {
        this(graph, stateStore, new InMemoryResumeLock());
    }

    public AuditState run(AuditState state) {
        if (state == null) {
            throw new IllegalArgumentException("state 不能为空");
        }
        if (state.getExecutionPath() == null) {
            state.setExecutionPath(new ArrayList<>());
        }
        if (state.getStartTimeMs() == 0L) {
            state.setStartTimeMs(System.currentTimeMillis());
        }
        state.setStatus(GraphStatus.RUNNING);
        if (state.getCurrentNode() == null || state.getCurrentNode().isBlank()) {
            state.setCurrentNode(graph.getEntryNode());
        }
        return executeLoop(state, state.getCurrentNode());
    }

    /**
     * 人工复核后恢复执行。
     *
     * 执行顺序：
     * 1. 参数校验（traceId、humanDecision），不合法抛 IllegalArgumentException -> 400
     * 2. 抢锁，失败抛 AuditStateConflictException -> 409
     * 3. 锁内查状态，查不到抛 IllegalArgumentException -> 400
     * 4. 校验状态必须 SUSPENDED，否则抛 AuditStateConflictException -> 409
     * 5. 注入人工结论并推进；所有保存点走 CAS，冲突抛 409
     * 6. finally 释放锁
     */
    public AuditState resume(String traceId,
                             String humanDecision,
                             String humanComment,
                             String reviewerId) {
        // 1. 参数校验：traceId 非空
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId 不能为空");
        }

        // 2. 人工结论白名单：只允许 PASS / REJECT
        AuditDecision decision;
        try {
            decision = AuditDecision.valueOf(humanDecision);
        } catch (Exception ex) {
            throw new IllegalArgumentException("humanDecision 只能为 PASS 或 REJECT");
        }
        if (decision != AuditDecision.PASS && decision != AuditDecision.REJECT) {
            throw new IllegalArgumentException("humanDecision 只能为 PASS 或 REJECT");
        }

        // 3. 抢锁。失败直接 409，不自旋等待
        String lockValue = resumeLock.tryLock(traceId, RESUME_LOCK_TTL_SECONDS);
        if (lockValue == null) {
            throw new AuditStateConflictException("该工单正在被其他审核员处理，请勿重复提交");
        }

        try {
            // 4. 锁内查状态。查不到是 400（参数问题），不是 409
            AuditState state = stateStore.findByTraceId(traceId)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "未找到 traceId 对应状态: " + traceId));

            // 5. 状态校验：只有 SUSPENDED 能 resume
            if (state.getStatus() != GraphStatus.SUSPENDED) {
                throw new AuditStateConflictException(
                        "只有 SUSPENDED 状态才能 resume，当前状态: " + state.getStatus());
            }

            // 6. 注入人工结论并推进
            state.setHumanDecision(decision);
            state.setHumanComment(humanComment);
            state.setReviewerId(reviewerId);
            state.setStatus(GraphStatus.RUNNING);

            String currentNode = state.getCurrentNode();
            EdgeRouter router = graph.getRouter(currentNode);
            if (router == null) {
                throw new IllegalStateException("当前节点缺少路由: " + currentNode);
            }

            String next = router.route(state);
            if (END.equals(next)) {
                state.setStatus(GraphStatus.COMPLETED);
                saveOrConflict(state);
                return state;
            }
            return executeLoop(state, next);
        } finally {
            // 必须释放锁。unlock 内部校验 lockValue，
            // 即使锁过期被他人抢走，也不会误删他人锁
            resumeLock.unlock(traceId, lockValue);
        }
    }

    private AuditState executeLoop(AuditState state, String startNode) {
        String current = startNode;
        int steps = 0;

        while (true) {
            if (++steps > MAX_STEPS) {
                state.setStatus(GraphStatus.FAILED);
                saveOrConflict(state);
                throw new IllegalStateException("图执行超过最大步数 " + MAX_STEPS);
            }

            state.setCurrentNode(current);
            AuditNode node = graph.getNode(current);
            if (node == null) {
                throw new IllegalStateException("节点不存在: " + current);
            }

            state.getExecutionPath().add(node.name());
            NodeResult result = node.execute(state);

            if (result.interrupted()) {
                state.setStatus(GraphStatus.SUSPENDED);
                saveOrConflict(state);
                return state;
            }

            EdgeRouter router = graph.getRouter(current);
            if (router == null) {
                throw new IllegalStateException("节点缺少路由: " + current);
            }

            String next = router.route(state);
            if (END.equals(next)) {
                state.setStatus(GraphStatus.COMPLETED);
                saveOrConflict(state);
                return state;
            }
            current = next;
        }
    }

    /**
     * 通过版本 CAS 保存状态；失败立即以 409 终止本次执行。
     *
     * 语义：该工单状态已被他人变更。
     * 为什么不能重试覆盖：
     * - 锁 TTL 过期后，另一个 resume 可能已经写入合法结论；
     * - 本次执行基于旧版本读到的状态，重试会用旧事实覆盖新结论（丢更新）。
     * 因此 CAS 失败必须终止并返回 409，由调用方刷新状态后决定是否重新操作。
     *
     * 版本自增：
     * - saveIfVersion 成功时会把 state.version 更新为 expectedVersion + 1；
     * - 同一请求内多次保存时，下一次 saveOrConflict 自动使用新版本，无需重新读 Redis。
     */
    private void saveOrConflict(AuditState state) {
        long expectedVersion = state.getVersion();
        if (!stateStore.saveIfVersion(state, expectedVersion)) {
            throw new AuditStateConflictException("该工单状态已被他人变更");
        }
    }
}