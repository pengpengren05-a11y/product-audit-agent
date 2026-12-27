package com.audit.agent.graph.engine;

import com.audit.agent.exception.AuditStateConflictException;
import com.audit.agent.graph.lock.InMemoryResumeLock;
import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.graph.state.GraphStatus;
import com.audit.agent.graph.store.InMemoryStateStore;
import com.audit.agent.model.enums.AuditDecision;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.audit.agent.exception.AuditStateConflictException;

/**
 * resume 并发测试。
 *
 * 目的：验证 10 个线程同时对同一个 SUSPENDED 工单 resume，
 * 有且仅有 1 个成功，其余 9 个全部抛 AuditStateConflictException（409 语义）。
 *
 * 为什么用 InMemoryStateStore + InMemoryResumeLock：
 * 脱离 Redis 独立运行，测试稳定、无外部依赖；
 * 内存锁的 putIfAbsent/remove(key,value) 与 Redis 的 SET NX EX/Lua 语义一致。
 *
 * 为什么用最小拓扑（human_review -> END）：
 * 本测试只关心 resume 的并发保护，不关心后续节点逻辑。
 * human_review 的 router 直接返回 END，resume 成功路径最短，减少无关干扰。
 */
class GraphExecutorConcurrencyTest {

    @Test
    void concurrentResume_onlyOneSucceedsOthersConflict() throws Exception {
        // 最小图：只需要 human_review 的路由指向 END
        AuditNode humanNode = mock(AuditNode.class);
        when(humanNode.name()).thenReturn("human_review");
        when(humanNode.execute(any())).thenReturn(NodeResult.proceed());

        AuditGraph graph = new AuditGraph(
                "human_review",
                Map.of("human_review", humanNode),
                Map.of("human_review", state -> "END")
        );

        InMemoryStateStore stateStore = new InMemoryStateStore();
        InMemoryResumeLock resumeLock = new InMemoryResumeLock();
        GraphExecutor executor = new GraphExecutor(graph, stateStore, resumeLock);

        // 预置一个 SUSPENDED 工单
        AuditState state = new AuditState();
        state.setTraceId("trace-concurrent");
        state.setStatus(GraphStatus.SUSPENDED);
        state.setCurrentNode("human_review");
        stateStore.save(state);

        int threads = 10;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger conflictCount = new AtomicInteger();
        AtomicInteger otherErrorCount = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        // 所有线程先等在同一个闸门，确保尽量同时抢锁
                        start.await();
                        executor.resume("trace-concurrent", "PASS",
                                "comment-" + idx, "reviewer-" + idx);
                        successCount.incrementAndGet();
                    } catch (AuditStateConflictException e) {
                        conflictCount.incrementAndGet();
                    } catch (Exception e) {
                        otherErrorCount.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
            }

            // 放行所有线程
            start.countDown();

            // 等待全部线程结束；10 秒是防测试挂死的保护
            assertTrue(done.await(10, TimeUnit.SECONDS), "并发 resume 测试超时");
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, successCount.get(), "有且仅有 1 个 resume 成功");
        assertEquals(threads - 1, conflictCount.get(), "其余全部应为 409 冲突");
        assertEquals(0, otherErrorCount.get(), "不应出现其他异常");

        // 成功后状态应为 COMPLETED，人工结论已注入
        AuditState finalState = stateStore.findByTraceId("trace-concurrent").orElseThrow();
        assertEquals(GraphStatus.COMPLETED, finalState.getStatus());
        assertEquals(AuditDecision.PASS, finalState.getHumanDecision());
    }
}