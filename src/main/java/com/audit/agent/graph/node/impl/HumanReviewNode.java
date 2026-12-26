package com.audit.agent.graph.node.impl;

import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import org.springframework.stereotype.Component;

/**
 * 人工复核节点。
 *
 * 关键行为：如果 state.humanDecision 为 null，就 interrupt 挂起；
 * 如果非 null（意味着 resume 已经注入了人工结论），就 proceed 继续。
 *
 * 这是一个「幂等节点」：同一个 state 在挂起前和 resume 后会被执行两次，
 * 第一次挂起、第二次放行。所以它不能有副作用，只能根据 state 做判断。
 *
 * 为什么用 humanDecision == null 判断而不是看 status：
 * 因为 status 在 resume 入口已经被改为 RUNNING，此时节点看到的 status 是 RUNNING，
 * 无法区分"首次进入"和"恢复后进入"。humanDecision 才是可靠的区分信号。
 */
@Component
public class HumanReviewNode implements AuditNode {

    @Override
    public String name() {
        return "human_review";
    }

    @Override
    public NodeResult execute(AuditState state) {
        if (state.getHumanDecision() == null) {
            // 首次进入：挂起。interruptReason 只进日志，不进业务字段
            return NodeResult.interrupt("等待人工复核");
        }
        // 恢复后进入：人工结论已在 resume 时注入，放行到 final_decision
        return NodeResult.proceed();
    }
}