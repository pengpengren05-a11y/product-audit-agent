package com.audit.agent.graph.node.impl;

import com.audit.agent.engine.llm.ComplianceAiAssistant;
import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.response.LlmAuditOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * LLM 评估节点。
 *
 * Fail-Safe 是硬要求，体现在三处：
 * 1. 整个 LLM 调用包裹 try-catch，任何异常都降级为"人工审核"而不是抛出
 * 2. output == null 或 decision == null 也要降级（模型返回空/解析失败不抛异常的情况）
 * 3. 降级时同时置 llmFallback=true 和 llmConfidence=0.0，确保 confidence_gate 一定路由到人工
 *
 * 为什么降级时还要设 llmDecision=MANUAL：
 * 双重保险。如果未来 confidence_gate 的路由函数调整，只判断 llmDecision == MANUAL，
 * 而没有检查 llmFallback，也能正确走人工。
 */
@Component
public class LlmEvaluateNode implements AuditNode {

    private static final Logger log = LoggerFactory.getLogger(LlmEvaluateNode.class);

    private final ComplianceAiAssistant complianceAiAssistant;

    public LlmEvaluateNode(ComplianceAiAssistant complianceAiAssistant) {
        this.complianceAiAssistant = complianceAiAssistant;
    }

    @Override
    public String name() {
        return "llm_evaluate";
    }

    @Override
    public NodeResult execute(AuditState state) {
        try {
            // 注意：ComplianceAiAssistant 有 @V 注解，方法参数名和 @V 里的名字一致，
            // 所以这里按位置传参即可。如果未来签名变了（比如加了 productId），需要同步改这里
            LlmAuditOutput output = complianceAiAssistant.audit(
                    state.getTitle(), state.getDescription());

            // 防御空返回：
            // DeepSeek 的 JSON Output 在 prompt 缺 "json" 关键词时可能返回空白，
            // 解析成 LlmAuditOutput 时可能得到 null 或者 decision=null 的对象。
            // 这种情况下不能假设模型正常工作，必须降级
            if (output == null || output.decision() == null) {
                markFallback(state, "LLM 返回为空，降级人工审核");
                return NodeResult.proceed();
            }

            // 正常路径：写入 LLM 产物。
            // llmFallback 显式置 false，防止复用 state 对象时残留上次的 fallback 标记
            state.setLlmDecision(output.decision());
            state.setLlmConfidence(output.confidence());
            state.setLlmReason(output.reason());
            state.setLlmFallback(false);
        } catch (Exception ex) {
            // 捕获所有异常：超时（SocketTimeoutException）、网络错误（ConnectException）、
            // JSON 解析异常（JsonParseException）、LangChain4j 包装的运行时异常等。
            // 这里故意用 Exception 而不是细分，因为阶段 2 的兜底策略统一是"降级人工"，
            // 细分异常类型只影响日志，不影响行为——用 log 的 message 区分即可
            log.error("LLM 评估异常，traceId={}，降级人工审核", state.getTraceId(), ex);
            markFallback(state, "LLM 调用异常，降级人工审核");
        }
        // 无论成功还是降级都 proceed：
        // 降级后的下一步路由由 confidence_gate 根据 llmFallback / llmConfidence 决定去 human_review，
        // 节点不直接 interrupt，因为"是否需要人工"是路由决策，不是节点决策。
        // 这样做的代价是 confidence_gate 节点看起来"没做事"——但那正是它的职责：给路由一个落点
        return NodeResult.proceed();
    }

    /**
     * 统一降级写入。
     * 三个字段必须一起设：
     * - llmDecision = MANUAL：即便路由只看决策也知道要人工
     * - llmConfidence = 0.0：确保 confidence < threshold 成立，即使路由不检查 llmFallback 也能拦
     * - llmFallback = true：最显式的降级标记，日志/排查时一眼可见
     */
    private void markFallback(AuditState state, String reason) {
        state.setLlmDecision(AuditDecision.MANUAL);
        state.setLlmConfidence(0.0);
        state.setLlmReason(reason);
        state.setLlmFallback(true);
    }
}