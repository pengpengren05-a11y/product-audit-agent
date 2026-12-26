package com.audit.agent.graph.node.impl;

import com.audit.agent.engine.rule.RuleEngineService;
import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.model.response.RuleCheckResult;
import org.springframework.stereotype.Component;

/**
 * 规则初筛节点。
 *
 * 职责：调用 DFA 规则引擎，把结果写到 state.ruleBlocked 和 state.hitWords。
 * 边界：
 * - 不做路由判断（路由在 AuditGraphConfig 里由 lambda 根据 ruleBlocked 决定）
 * - 不做失败短路返回（由路由函数跳到 final_decision，而不是节点自己 return 特殊值）
 * - 不调 LLM（这是 Fail-Fast 的核心，命中规则必须跳过 LLM）
 *
 * 为什么这里没有 try-catch：
 * RuleEngineService 是本地纯内存计算（DFA 匹配），没有 IO 和网络，
 * 抛异常只能是 OOM 或程序 bug，属于基础设施问题，不该被业务层吞掉。
 * 这和 LlmEvaluateNode 的 Fail-Safe 是不同的——LLM 有网络和解析风险，必须兜。
 */
@Component
public class RuleCheckNode implements AuditNode {

    private final RuleEngineService ruleEngineService;

    public RuleCheckNode(RuleEngineService ruleEngineService) {
        this.ruleEngineService = ruleEngineService;
    }

    @Override
    public String name() {
        return "rule_check";
    }

    @Override
    public NodeResult execute(AuditState state) {
        RuleCheckResult result = ruleEngineService.check(state.getTitle(), state.getDescription());
        // 防御 null：虽然 DfaRuleEngineImpl 正常不会返回 null，
        // 但 Stage 2 引入了接口抽象（RuleEngineService），未来可能有其他实现返回 null。
        // 当 result 为 null 时保守处理为"未命中"，让 LLM 去兜底，避免 NPE 打断执行
        if (result == null) {
            state.setRuleBlocked(false);
            state.setHitWords(java.util.List.of());
        } else {
            state.setRuleBlocked(result.blocked());
            state.setHitWords(result.hitWords());
        }
        // 无论命中与否都 proceed：
        // 命中与否的决策权在路由函数，节点不在这里做控制流干预。
        // 这样如果未来要加"命中但只警告不拦截"，只改路由不需要改节点
        return NodeResult.proceed();
    }
}