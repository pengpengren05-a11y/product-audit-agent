package com.audit.agent.graph.engine;

import com.audit.agent.graph.edge.EdgeRouter;
import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.graph.state.GraphStatus;
import com.audit.agent.graph.store.StateStore;
import com.audit.agent.model.enums.AuditDecision;
import org.springframework.stereotype.Component;

import java.util.ArrayList;

/**
 * 轻量图执行器，负责三件事：
 * 1. 驱动节点按路由流转（run / executeLoop）
 * 2. 处理挂起（interrupt -> SUSPENDED -> 持久化）
 * 3. 处理恢复（resume -> 校验状态 -> 注入人工结论 -> 继续执行）
 *
 * 边界说明：
 * - 引擎不感知业务结论对错，只按路由函数走
 * - 引擎独占修改 status / currentNode / executionPath / startTimeMs
 * - 节点异常由节点自己捕获（Fail-Safe），引擎不负责兜底业务异常
 * - MAX_STEPS 是图死循环保护，不是业务重试上限
 */
@Component
public class GraphExecutor {

    /**
     * 图最大执行步数。
     * 不是业务重试次数，是防御路由配置错误导致的死循环（A->B->A->...）。
     * 10 的取值依据：当前拓扑最长路径 rule_check -> llm_evaluate -> confidence_gate
     * -> human_review -> final_decision = 5 步，留 2 倍余量。
     * 如果后续拓扑加节点，需要同步上调，否则会误伤正常路径。
     */
    private static final int MAX_STEPS = 10;

    /** 哨兵值，表示图执行结束。选字符串而不是 null 是为了和"路由没配"区分开 */
    private static final String END = "END";

    private final AuditGraph graph;
    private final StateStore stateStore;

    public GraphExecutor(AuditGraph graph, StateStore stateStore) {
        this.graph = graph;
        this.stateStore = stateStore;
    }

    /**
     * 启动一次图执行。
     *
     * 入参 state 由 Service 创建，必须带 traceId 和商品字段；
     * currentNode / executionPath / status 由引擎自己初始化，调用方不需要预设。
     *
     * @return 执行后的 state（COMPLETED 或 SUSPENDED；FAILED 会以异常抛出，不返回）
     */
    public AuditState run(AuditState state) {
        if (state == null) {
            throw new IllegalArgumentException("state 不能为空");
        }
        // 防御 null：resume 后的 state 会复用同一个对象，如果它被外部序列化/反序列化过，
        // 集合字段可能是 null，这里补一次保险
        if (state.getExecutionPath() == null) {
            state.setExecutionPath(new ArrayList<>());
        }
        // 只在首次 run 时初始化 startTimeMs，避免 resume 时重新计时把总耗时算少
        if (state.getStartTimeMs() == 0L) {
            state.setStartTimeMs(System.currentTimeMillis());
        }
        // 入口统一置为 RUNNING：如果上层传进来的是 SUSPENDED（比如误复用），
        // 这里纠正为 RUNNING，避免状态语义错乱
        state.setStatus(GraphStatus.RUNNING);
        // 首次 run 时 currentNode 为空，从入口节点开始；
        // 如果调用方预设了 currentNode，尊重它（比如手工重跑某个节点）
        if (state.getCurrentNode() == null || state.getCurrentNode().isBlank()) {
            state.setCurrentNode(graph.getEntryNode());
        }
        return executeLoop(state, state.getCurrentNode());
    }

    /**
     * 人工复核后恢复执行。
     *
     * 前置条件（不满足直接抛异常，不要静默吞掉）：
     * 1. traceId 必须存在且能查到状态
     * 2. 状态必须是 SUSPENDED（否则可能是重复 resume 或根本没挂起过）
     * 3. 人工结论必须是 PASS 或 REJECT（MANUAL 是模型结论，不是人工结论）
     *
     * @return 执行到 COMPLETED 的 state
     */
    public AuditState resume(String traceId,
                             String humanDecision,
                             String humanComment,
                             String reviewerId) {
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId 不能为空");
        }
        // 查不到 traceId：可能是 traceId 拼错、或 InMemoryStore 重启丢了。
        // 用 IllegalArgumentException 而不是 IllegalStateException，
        // 语义上这是"入参问题"，Controller 会统一映射为 400
        AuditState state = stateStore.findByTraceId(traceId)
                .orElseThrow(() -> new IllegalArgumentException("未找到 traceId 对应状态: " + traceId));

        // 状态校验：只有 SUSPENDED 才能 resume。
        // 防两种典型误用：
        // - 已经 COMPLETED 的 traceId 被重复 resume（重复审批）
        // - 从未挂起的 traceId 被 resume（越权推进）
        if (state.getStatus() != GraphStatus.SUSPENDED) {
            throw new IllegalStateException(
                    "只有 SUSPENDED 状态才能 resume，当前状态: " + state.getStatus());
        }

        // 人工结论白名单校验。
        // 为什么不允许 MANUAL：MANUAL 是"降级/不确定"语义，
        // 人工复核必须给出确定结论（通过或拒绝），允许 MANUAL 会让流程卡在不确定状态。
        AuditDecision decision;
        try {
            decision = AuditDecision.valueOf(humanDecision);
        } catch (Exception ex) {
            // 捕获 IllegalArgument / NullPointer 等，统一转成参数异常，
            // 避免不同异常类型导致 Controller 映射逻辑分叉
            throw new IllegalArgumentException("humanDecision 只能为 PASS 或 REJECT");
        }
        if (decision != AuditDecision.PASS && decision != AuditDecision.REJECT) {
            throw new IllegalArgumentException("humanDecision 只能为 PASS 或 REJECT");
        }

        // 注入人工产物。这是 resume 的"事实注入"环节：
        // 引擎不判断人工结论对错，只负责写入 state，后续 HumanReviewNode 和 FinalDecisionNode 据此继续
        state.setHumanDecision(decision);
        state.setHumanComment(humanComment);
        state.setReviewerId(reviewerId);
        // 状态回 RUNNING，准备继续执行。
        // 注意：这里不是直接标 COMPLETED，因为还要走 final_decision 节点做终审汇总
        state.setStatus(GraphStatus.RUNNING);

        // 推进到下一跳：挂起点是 human_review，根据拓扑，下一跳是 final_decision。
        // 让 router 决定而不是硬编码 "final_decision"，好处是拓扑调整后 resume 自动跟随
        String currentNode = state.getCurrentNode();
        EdgeRouter router = graph.getRouter(currentNode);
        if (router == null) {
            throw new IllegalStateException("当前节点缺少路由: " + currentNode);
        }

        String next = router.route(state);
        if (END.equals(next)) {
            // 边界：如果 human_review 直接连 END（当前拓扑没有这种情况），
            // 仍然正确落 COMPLETED 并持久化，避免调用方拿到 RUNNING 的中间态
            state.setStatus(GraphStatus.COMPLETED);
            stateStore.save(state);
            return state;
        }
        return executeLoop(state, next);
    }

    /**
     * 图执行主循环。run 和 resume 共用这段循环逻辑。
     *
     * 循环不变量：
     * - 每次迭代开始前，current 是"接下来要执行的节点名"
     * - 每次迭代结束，要么 return（挂起/完成），要么把 current 推进到下一跳
     * - 节点不能修改 status，只能在 interrupt 时让引擎改
     */
    private AuditState executeLoop(AuditState state, String startNode) {
        String current = startNode;
        int steps = 0;

        while (true) {
            // 步数保护：放 while 开头而不是节点执行后，避免"先执行再判断"导致多执行一步。
            // 超限视为引擎级错误：抛异常并且置 FAILED 落库，
            // 让运维能通过 traceId 查到是图配置问题而不是业务失败
            if (++steps > MAX_STEPS) {
                state.setStatus(GraphStatus.FAILED);
                stateStore.save(state);
                throw new IllegalStateException("图执行超过最大步数 " + MAX_STEPS);
            }

            // 在执行前更新 currentNode，这样如果节点内部异常，
            // 日志和状态里能反映"卡在哪个节点"
            state.setCurrentNode(current);
            AuditNode node = graph.getNode(current);
            if (node == null) {
                // 路由返回了未注册的节点名，属于装配 bug，不是业务异常
                throw new IllegalStateException("节点不存在: " + current);
            }

            // 先记录路径再执行节点，顺序有意：
            // - 节点内部如果抛异常，路径里至少包含"进入了这个节点"的信息，方便排查
            // - 挂起场景下，路径末尾就是挂起点，resume 时可以直观看到挂在哪
            state.getExecutionPath().add(node.name());

            NodeResult result = node.execute(state);

            // 挂起处理：立刻落库并返回，不继续路由。
            // 为什么要落库：resume 时要从 StateStore 找回 state，
            // 挂起状态如果不持久化，resume 会找不到 traceId。
            // 为什么不抛异常：挂起是正常业务分支，不是错误，抛异常会把 Controller 变成 4xx/5xx
            if (result.interrupted()) {
                state.setStatus(GraphStatus.SUSPENDED);
                stateStore.save(state);
                return state;
            }

            // 正常路径：路由到下一跳
            EdgeRouter router = graph.getRouter(current);
            if (router == null) {
                throw new IllegalStateException("节点缺少路由: " + current);
            }

            String next = router.route(state);
            if (END.equals(next)) {
                // 到达 END：图完成。
                // 注意只标 COMPLETED，不在这里计算 finalDecision——
                // finalDecision 应该已经在 final_decision 节点里算好了。
                // 引擎只负责"图执行完了"这个事实
                state.setStatus(GraphStatus.COMPLETED);
                stateStore.save(state);
                return state;
            }
            // 推进游标，进入下一轮
            current = next;
        }
    }
}