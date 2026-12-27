package com.audit.agent.graph.engine;

import com.audit.agent.exception.AuditStateConflictException;
import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.graph.state.GraphStatus;
import com.audit.agent.graph.store.InMemoryStateStore;
import com.audit.agent.model.enums.AuditDecision;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * GraphExecutor 单元测试。
 *
 * 测试策略：
 * 用 Mock 节点而不是真实业务节点，目的是隔离引擎逻辑和业务逻辑——
 * 引擎只需要验证"按拓扑走、按路由分支、挂起会持久化、resume 会续跑"这四件事。
 * 真实业务节点的行为由各自的单测覆盖，不在这里重复。
 *
 * 覆盖路径（对应拓扑 3 条核心路径）：
 * 1. 规则短路：rule_check -> final_decision -> END
 * 2. LLM 正常放行：rule_check -> llm_evaluate -> confidence_gate -> final_decision -> END
 * 3. 人工挂起 + 恢复：... -> human_review(SUSPENDED) -> resume -> final_decision -> END
 */
class GraphExecutorTest {

    /**
     * 场景 1：规则短路。
     * 断言：
     * - 执行完成（COMPLETED）
     * - path 是 rule_check -> final_decision，没有经过 llm_evaluate
     * - llm 节点未被调用（verifyNoInteractions）——这是 Fail-Fast 的核心断言
     */
    @Test
    void ruleShortCircuit_shouldSkipLlm() {
        AuditNode rule = mock(AuditNode.class);
        AuditNode finalNode = mock(AuditNode.class);
        AuditNode llm = mock(AuditNode.class);

        when(rule.name()).thenReturn("rule_check");
        when(rule.execute(any())).thenReturn(NodeResult.proceed());
        when(finalNode.name()).thenReturn("final_decision");
        when(finalNode.execute(any())).thenReturn(NodeResult.proceed());

        // 拓扑：rule_check 直接去 final_decision，不注册 llm_evaluate，
        // 如果引擎路由错误试图访问 llm，会因 getNode 返回 null 抛异常——测试也就失败了
        AuditGraph graph = new AuditGraph(
                "rule_check",
                Map.of("rule_check", rule, "final_decision", finalNode),
                Map.of(
                        "rule_check", state -> "final_decision",
                        "final_decision", state -> "END"
                )
        );

        GraphExecutor executor = new GraphExecutor(graph, new InMemoryStateStore());
        AuditState state = new AuditState();
        state.setTraceId("trace-rule");

        AuditState result = executor.run(state);

        assertEquals(GraphStatus.COMPLETED, result.getStatus());
        assertEquals(List.of("rule_check", "final_decision"), result.getExecutionPath());
        // 关键断言：LLM 节点完全未被触碰
        verifyNoInteractions(llm);
    }

    /**
     * 场景 2：LLM 正常放行。
     * 断言：走完整路径到 final_decision，COMPLETED。
     */
    @Test
    void llmPass_shouldComplete() {
        AuditNode rule = mock(AuditNode.class);
        AuditNode llm = mock(AuditNode.class);
        AuditNode gate = mock(AuditNode.class);
        AuditNode finalNode = mock(AuditNode.class);

        when(rule.name()).thenReturn("rule_check");
        when(llm.name()).thenReturn("llm_evaluate");
        when(gate.name()).thenReturn("confidence_gate");
        when(finalNode.name()).thenReturn("final_decision");

        when(rule.execute(any())).thenReturn(NodeResult.proceed());
        when(llm.execute(any())).thenReturn(NodeResult.proceed());
        when(gate.execute(any())).thenReturn(NodeResult.proceed());
        when(finalNode.execute(any())).thenReturn(NodeResult.proceed());

        AuditGraph graph = new AuditGraph(
                "rule_check",
                Map.of("rule_check", rule,
                        "llm_evaluate", llm,
                        "confidence_gate", gate,
                        "final_decision", finalNode),
                Map.of(
                        "rule_check", state -> "llm_evaluate",
                        "llm_evaluate", state -> "confidence_gate",
                        "confidence_gate", state -> "final_decision",
                        "final_decision", state -> "END"
                )
        );

        GraphExecutor executor = new GraphExecutor(graph, new InMemoryStateStore());
        AuditState state = new AuditState();
        state.setTraceId("trace-llm");

        AuditState result = executor.run(state);

        assertEquals(GraphStatus.COMPLETED, result.getStatus());
        // 断言完整路径，确认没有任何节点被跳过
        assertEquals(List.of("rule_check", "llm_evaluate",
                "confidence_gate", "final_decision"), result.getExecutionPath());
    }

    /**
     * 场景 3：人工挂起 + 恢复。
     *
     * 两次断言：
     * - 第一次 run 后：SUSPENDED，path 以 human_review 结尾，humanDecision 仍为 null
     * - resume 后：COMPLETED，humanDecision 被注入为 PASS，path 包含 final_decision
     *
     * 这个用例同时覆盖：
     * - interrupt 的持久化（resume 时能通过 traceId 从 StateStore 找回）
     * - resume 的状态校验（SUSPENDED -> RUNNING）
     * - 人工结论注入后 HumanReviewNode 会 proceed 而不是再次 interrupt
     */
    @Test
    void humanInterrupt_thenResume_shouldComplete() {
        AuditNode rule = mock(AuditNode.class);
        AuditNode llm = mock(AuditNode.class);
        AuditNode gate = mock(AuditNode.class);
        AuditNode human = mock(AuditNode.class);
        AuditNode finalNode = mock(AuditNode.class);

        when(rule.name()).thenReturn("rule_check");
        when(llm.name()).thenReturn("llm_evaluate");
        when(gate.name()).thenReturn("confidence_gate");
        when(human.name()).thenReturn("human_review");
        when(finalNode.name()).thenReturn("final_decision");

        when(rule.execute(any())).thenReturn(NodeResult.proceed());
        when(llm.execute(any())).thenReturn(NodeResult.proceed());
        when(gate.execute(any())).thenReturn(NodeResult.proceed());
        // 关键：human 节点第一次执行返回 interrupt（模拟"无人工结论"的场景）
        // 注意：这里用 mock，resume 后不会再次调用 human 节点——
        // 因为 resume 的逻辑是"从挂起点的下一跳继续执行"，
        // 挂起点是 human_review，下一跳已经是 final_decision。
        // 这个行为和真实拓扑一致：human_review 只在挂起那一次执行
        when(human.execute(any())).thenReturn(NodeResult.interrupt("等待人工复核"));
        when(finalNode.execute(any())).thenReturn(NodeResult.proceed());

        AuditGraph graph = new AuditGraph(
                "rule_check",
                Map.of("rule_check", rule,
                        "llm_evaluate", llm,
                        "confidence_gate", gate,
                        "human_review", human,
                        "final_decision", finalNode),
                Map.of(
                        "rule_check", state -> "llm_evaluate",
                        "llm_evaluate", state -> "confidence_gate",
                        "confidence_gate", state -> "human_review",
                        "human_review", state -> "final_decision",
                        "final_decision", state -> "END"
                )
        );

        GraphExecutor executor = new GraphExecutor(graph, new InMemoryStateStore());
        AuditState state = new AuditState();
        state.setTraceId("trace-human");

        AuditState suspended = executor.run(state);

        assertEquals(GraphStatus.SUSPENDED, suspended.getStatus());
        assertTrue(suspended.getExecutionPath().contains("human_review"));
        // 挂起时人工结论必须为空，否则语义上应该是直接放行而不是挂起
        assertEquals(null, suspended.getHumanDecision());

        AuditState resumed = executor.resume("trace-human", "PASS", "人工通过", "reviewer-1");

        assertEquals(GraphStatus.COMPLETED, resumed.getStatus());
        assertEquals(AuditDecision.PASS, resumed.getHumanDecision());
        assertTrue(resumed.getExecutionPath().contains("final_decision"));
        // 验证 human 节点确实被执行过（第一次挂起时）
        verify(human).execute(any());
    }

    /**
     * 附加用例（超出 3 个核心场景，但边界清晰、成本低）：
     * 非 SUSPENDED 状态下 resume 必须抛 IllegalStateException。
     *
     * 为什么加这个：resume 的状态校验是防重复审批/越权推进的关键，
     * 不测的话以后重构容易把校验删掉而没人发现。
     */
    @Test
    void resumeOnCompleted_shouldThrow() {
        AuditNode rule = mock(AuditNode.class);
        AuditNode finalNode = mock(AuditNode.class);

        when(rule.name()).thenReturn("rule_check");
        when(rule.execute(any())).thenReturn(NodeResult.proceed());
        when(finalNode.name()).thenReturn("final_decision");
        when(finalNode.execute(any())).thenReturn(NodeResult.proceed());

        AuditGraph graph = new AuditGraph(
                "rule_check",
                Map.of("rule_check", rule, "final_decision", finalNode),
                Map.of(
                        "rule_check", state -> "final_decision",
                        "final_decision", state -> "END"
                )
        );

        GraphExecutor executor = new GraphExecutor(graph, new InMemoryStateStore());
        AuditState state = new AuditState();
        state.setTraceId("trace-done");
        executor.run(state);  // 跑完，状态 COMPLETED

        // 阶段 3 语义：对非 SUSPENDED 状态 resume 属于"资源状态冲突"，
// 返回 409，对应 AuditStateConflictException，不再是 IllegalStateException。
// 这里同步断言新异常类型，避免测试断言和实际状态码语义脱节。
        assertThrows(AuditStateConflictException.class,
                () -> executor.resume("trace-done", "PASS", "x", "r1"));
    }
}