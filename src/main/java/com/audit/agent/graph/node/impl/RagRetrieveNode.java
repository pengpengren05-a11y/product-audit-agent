package com.audit.agent.graph.node.impl;

import com.audit.agent.graph.node.AuditNode;
import com.audit.agent.graph.node.NodeResult;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.rag.RegulationRetriever;
import com.audit.agent.rag.model.RegulationChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 法规 RAG 检索节点。
 *
 * Fail-Safe：任何检索异常都捕获并置 ragFallback=true，
 * 由 confidence_gate 路由到 human_review，不向外抛 500。
 */
@Component
public class RagRetrieveNode implements AuditNode {

    private static final Logger log = LoggerFactory.getLogger(RagRetrieveNode.class);

    private final RegulationRetriever retriever;
    private final int topK;

    public RagRetrieveNode(RegulationRetriever retriever,
                           @Value("${audit.rag.top-k:3}") int topK) {
        this.retriever = retriever;
        this.topK = topK;
    }

    @Override
    public String name() {
        return "rag_retrieve";
    }

    @Override
    public NodeResult execute(AuditState state) {
        try {
            List<RegulationChunk> rules = retriever.retrieve(
                    state.getTitle(), state.getDescription(), state.getCategory(), topK);
            state.setRetrievedRules(rules);
            if (rules == null || rules.isEmpty()) {
                log.warn("法规召回为空，traceId={}，按检索降级转人工", state.getTraceId());
                state.setRagFallback(true);
            } else {
                state.setRagFallback(false);
            }
        } catch (Exception ex) {
            log.error("RAG 检索异常，traceId={}，降级转人工", state.getTraceId(), ex);
            state.setRetrievedRules(List.of());
            state.setRagFallback(true);
        }
        return NodeResult.proceed();
    }

}