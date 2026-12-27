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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 resume 路径的 CAS 冲突：
 * 读到 SUSPENDED 后、写回前，存储被他人抢先更新版本，
 * 本次 resume 必须抛 AuditStateConflictException（409），
 * 且存储侧保持对方状态，不能被本次 resume 覆盖。
 */
class GraphExecutorCasConflictTest {

    @Test
    void resume_shouldConflictWhenStorageVersionChangedBeforeSave() {
        // 图：human_review -> final_decision -> END
        AuditNode human = mock(AuditNode.class);
        when(human.name()).thenReturn("human_review");
        when(human.execute(any())).thenReturn(NodeResult.proceed());

        InMemoryStateStore stateStore = new InMemoryStateStore();

        AuditNode finalNode = mock(AuditNode.class);
        when(finalNode.name()).thenReturn("final_decision");
        when(finalNode.execute(any())).thenAnswer(invocation -> {
            // 在本次 resume 读到 SUSPENDED 并推进到 final_decision 之后，
            // 模拟另一个审核员/实例抢先 CAS 成功，把存储版本从 1 推进到 2
            AuditState other = new AuditState();
            other.setTraceId("trace-cas-conflict");
            other.setStatus(GraphStatus.COMPLETED);
            other.setHumanDecision(AuditDecision.REJECT);
            other.setHumanComment("other reviewer");
            boolean ok = stateStore.saveIfVersion(other, 1L);
            assertTrue(ok);
            return NodeResult.proceed();
        });

        AuditGraph graph = new AuditGraph(
                "human_review",
                Map.of("human_review", human, "final_decision", finalNode),
                Map.of(
                        "human_review", state -> "final_decision",
                        "final_decision", state -> "END"
                )
        );

        InMemoryResumeLock resumeLock = new InMemoryResumeLock();
        GraphExecutor executor = new GraphExecutor(graph, stateStore, resumeLock);

        // 预置一个 SUSPENDED 工单：saveIfVersion(state, 0) 成功，版本变为 1
        AuditState state = new AuditState();
        state.setTraceId("trace-cas-conflict");
        state.setStatus(GraphStatus.SUSPENDED);
        state.setCurrentNode("human_review");
        assertTrue(stateStore.saveIfVersion(state, 0L));
        assertEquals(1L, state.getVersion());

        // resume 会读到 version=1，推进到 final_decision；
        // final_decision 节点内他人 CAS 到 version=2；
        // 随后本次执行 END 保存时 saveIfVersion(state, 1) 应失败并抛 409。
        AuditStateConflictException ex = assertThrows(
                AuditStateConflictException.class,
                () -> executor.resume("trace-cas-conflict", "PASS", "this reviewer", "r1"));

        assertEquals("该工单状态已被他人变更", ex.getMessage());

        // 存储侧必须仍是对方的 COMPLETED / REJECT 状态，不能被本次 PASS 覆盖
        AuditState stored = stateStore.findByTraceId("trace-cas-conflict").orElseThrow();
        assertEquals(GraphStatus.COMPLETED, stored.getStatus());
        assertEquals(AuditDecision.REJECT, stored.getHumanDecision());
        assertEquals("other reviewer", stored.getHumanComment());
        assertEquals(2L, stored.getVersion());
    }
}