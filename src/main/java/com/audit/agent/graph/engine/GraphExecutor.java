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
 * 边界说明：
 * - MAX_STEPS 只防图死循环，不是业务重试上限
 * - 引擎独占修改 status / currentNode / executionPath / startTimeMs
 * - 节点异常由节点自己捕获（Fail-Safe），引擎不兜底业务异常
 * - 分布式锁降低冲突概率，CAS 保证正确性；CAS 失败立即 409，禁止重试覆盖
 *
 * 关于“执行中崩溃”：
 * - resume 入口把 status 置为 RUNNING 后不会立即落库；
 *   Redis 中通常只会出现 SUSPENDED / COMPLETED / FAILED，不会持久化 RUNNING。
 * - 如果 resume 执行到一半进程崩溃，Redis 仍是 SUSPENDED，人工结论未落库；
 *   此时可以重试，但 final_decision 节点可能重复执行一次，
 *   重复执行的幂等性由节点和下游承担。
 * - 因此没有“RUNNING 卡死靠 updatedAtMs 自动恢复”的机制，
 *   updatedAtMs 只用于观测最近保存时间。
 */
@Component
public class GraphExecutor {

    private static final int MAX_STEPS = 10;
    private static final String END = "END";

    /**
     * resume 锁超时：15 秒。
     * 正常 resume 远小于 15 秒；持有者崩溃时靠 TTL 兜底。
     * 锁过期不等于安全，正确性由 saveIfVersion 的版本 CAS 保证。
     */
    private static final long RESUME_LOCK_TTL_SECONDS = 15L;

    private final AuditGraph graph;
    private final StateStore stateStore;
    private final ResumeLock resumeLock;

    @Autowired
    public GraphExecutor(AuditGraph graph, StateStore stateStore, ResumeLock resumeLock) {
        this.graph = graph;
        this.stateStore = stateStore;
        this.resumeLock = resumeLock;
    }

    /**
     * 兼容构造器：供阶段 2 单测和非 Spring 环境使用。
     * 内部用 InMemoryResumeLock，不跨实例。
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
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId 不能为空");
        }

        AuditDecision decision;
        try {
            decision = AuditDecision.valueOf(humanDecision);
        } catch (Exception ex) {
            throw new IllegalArgumentException("humanDecision 只能为 PASS 或 REJECT");
        }
        if (decision != AuditDecision.PASS && decision != AuditDecision.REJECT) {
            throw new IllegalArgumentException("humanDecision 只能为 PASS 或 REJECT");
        }

        String lockValue = resumeLock.tryLock(traceId, RESUME_LOCK_TTL_SECONDS);
        if (lockValue == null) {
            throw new AuditStateConflictException("该工单正在被其他审核员处理，请勿重复提交");
        }

        try {
            AuditState state = stateStore.findByTraceId(traceId)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "未找到 traceId 对应状态: " + traceId));

            if (state.getStatus() != GraphStatus.SUSPENDED) {
                throw new AuditStateConflictException(
                        "只有 SUSPENDED 状态才能 resume，当前状态: " + state.getStatus());
            }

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
     * - 本次执行基于旧版本读到的状态，重试会用旧事实覆盖新结论（丢更新）。
     * - 版本自增：saveIfVersion 成功后 state.version = expected + 1，
     *   同一请求内多次保存自动使用新版本，不需要重新读 Redis。
     */
    private void saveOrConflict(AuditState state) {
        long expectedVersion = state.getVersion();
        if (!stateStore.saveIfVersion(state, expectedVersion)) {
            throw new AuditStateConflictException("该工单状态已被他人变更");
        }
    }
}