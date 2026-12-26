package com.audit.agent.graph.node.impl;

import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;
import org.springframework.stereotype.Component;

/**
 * 终审节点，汇总前面所有产物，写入 finalDecision / finalSource / finalReason。
 *
 * 优先级（从高到低）：
 * 1. 规则命中：无论中间发生什么，只要 ruleBlocked=true，结论一定是 REJECT
 * 2. 人工结论：人工介入优先级高于 LLM（人工是最终兜底）
 * 3. LLM 结论：有就用，fallback 时 source 标 FALLBACK
 * 4. 兜底 MANUAL：前面都没产出时保守转人工
 *
 * 为什么用 if-else 而不是 switch：
 * 条件不是 state 上的单个字段，而是不同字段的组合，switch 反而别扭。
 *
 * 注意 AuditSource 的语义妥协：
 * 阶段 1 的 AuditSource 只有 RULE_ENGINE / LLM_EVALUATOR / FALLBACK，
 * 人工结论在这里暂用 FALLBACK。如果后续要区分人工来源，
 * 建议新增 HUMAN_REVIEW 枚举，而不是继续复用 FALLBACK。
 * 这里不擅自改枚举，是因为阶段 1 的 ProductAuditServiceImplTest 断言了 source 值，
 * 改枚举可能影响测试。
 */
@Component
public class FinalDecisionNode implements AuditNode {

    @Override
    public String name() {
        return "final_decision";
    }

    @Override
    public NodeResult execute(AuditState state) {
        // 分支 1：规则命中优先于一切。
        // 即便规则命中后还有 LLM/人工（正常情况下不会），也以规则为准——
        // 硬规则是合规红线，不能被 LLM 或人工覆盖
        if (state.isRuleBlocked()) {
            state.setFinalDecision(AuditDecision.REJECT);
            state.setFinalSource(AuditSource.RULE_ENGINE);
            state.setFinalReason("命中规则引擎敏感词: " + String.join(", ", state.getHitWords()));
            return NodeResult.proceed();
        }

        // 分支 2：人工结论优先于 LLM。
        // 走到这里意味着流程经过了 human_review 挂起并被 resume，
        // 人工给出了确定结论，此时 LLM 的原始判断已经不重要
        if (state.getHumanDecision() != null) {
            state.setFinalDecision(state.getHumanDecision());
            // 语义妥协见类注释
            state.setFinalSource(AuditSource.FALLBACK);
            state.setFinalReason(state.getHumanComment());
            return NodeResult.proceed();
        }

        // 分支 3：LLM 结论（未经人工介入直接放行的路径）
        if (state.getLlmDecision() != null) {
            state.setFinalDecision(state.getLlmDecision());
            // llmFallback=true 时说明 LLM 本身是降级的，source 要标 FALLBACK 而不是 LLM_EVALUATOR。
            // 注意这个分支正常情况下走不到（降级时 confidence_gate 会去 human_review），
            // 但保留判断是为了防御拓扑变化后的意外路径
            state.setFinalSource(state.isLlmFallback()
                    ? AuditSource.FALLBACK : AuditSource.LLM_EVALUATOR);
            state.setFinalReason(state.getLlmReason());
            return NodeResult.proceed();
        }

        // 分支 4：兜底。
        // 正常情况下不会走到这里（每条路径要么有规则结果、要么有人工、要么有 LLM），
        // 但如果拓扑被改坏或者 state 字段异常，宁可保守转 MANUAL 也不要默认 PASS
        state.setFinalDecision(AuditDecision.MANUAL);
        state.setFinalSource(AuditSource.FALLBACK);
        state.setFinalReason("无可用决策，转人工");
        return NodeResult.proceed();
    }
}