package com.audit.agent.rag;

import com.audit.agent.rag.model.RegulationChunk;

import java.util.List;

/**
 * 法规检索抽象。阶段 4 用本地 BGE 向量模型实现；
 * 后续可替换为远程向量库，不影响节点和图。
 */
public interface RegulationRetriever {

    /**
     * 按商品文案和类目检索法规片段。
     * @param topK 最多返回条数
     */
    List<RegulationChunk> retrieve(String title, String description, String category, int topK);

    /**
     * 当前知识库法规版本号，写入 AuditState.ruleVersion 和响应。
     */
    String currentRuleVersion();
}