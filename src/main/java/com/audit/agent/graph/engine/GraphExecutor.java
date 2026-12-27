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
 * 轻量图执行器（阶段 3：增加 resume 分布式锁）。
 *
 * 边界：
 * - MAX_STEPS 只防图死循环，不是业务重试上限
 * - 引擎独占修改 status / currentNode / executionPath / startTimeMs
 * - 节点异常由节点自己捕获（Fail-Safe），引擎不兜底业务异常
 * - resume 并发保护靠 ResumeLock，锁只包住 resume 的读-改-写，不包 run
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
     * 阶段 2 的 GraphExecutorTest 用的是这个构造器，不用改；
     * 阶段 3 的并发测试用 3 参构造器显式注入 InMemoryResumeLock。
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
     * 人工复核后恢复执行（阶段 3：加分布式锁 + 409 语义）。
     *
     * 执行顺序有意如此：
     * 1. 先做纯参数校验（traceId、humanDecision），不合法抛 400，不碰锁
     * 2. 再抢锁，抢不到抛 409，不查存储
     * 3. 拿到锁后查存储、校验状态、注入人工结论、推进到 COMPLETED
     * 4. finally 释放锁
     *
     * 为什么状态校验放在锁内：
     * 如果锁外先查 SUSPENDED 再抢锁，两个线程可能都看到 SUSPENDED，
     * 一个抢到锁处理完，另一个抢锁失败或拿到锁后状态已变，必须锁内再校验一次。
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

            // 5. 状态校验：只有 SUSPENDED 能 resume。
            // 阶段 3 改为 409：请求合法但和当前资源状态冲突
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
                stateStore.save(state);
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
                stateStore.save(state);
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
                stateStore.save(state);
                return state;
            }

            EdgeRouter router = graph.getRouter(current);
            if (router == null) {
                throw new IllegalStateException("节点缺少路由: " + current);
            }

            String next = router.route(state);
            if (END.equals(next)) {
                state.setStatus(GraphStatus.COMPLETED);
                stateStore.save(state);
                return state;
            }
            current = next;
        }
    }
}