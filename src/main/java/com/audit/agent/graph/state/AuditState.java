package com.audit.agent.graph.state;

import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;
import com.audit.agent.rag.model.RegulationChunk;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 图执行上下文。
 *
 * 阶段 3 序列化契约：
 * 1. @JsonIgnoreProperties(ignoreUnknown = true)：
 *    后续加字段时，旧 JSON 反序列化不会因未知字段报错，前后版本可共存。
 * 2. 无参构造器：类里不写任何构造器，Java 自动生成，Jackson 反序列化用它。
 * 3. llmDecision / humanDecision 可为 null：Jackson 对 null 枚举字段默认正常处理；
 *    反序列化时字符串必须是枚举名（PASS/REJECT/MANUAL），大小写敏感。
 * 4. 集合字段用 ArrayList 初始化并在 setter 里防御 null。
 *
 * 阶段 3 版本号与时间戳：
 * 5. version：乐观锁版本号。初始为 0，CAS 成功保存后由 StateStore 自增为 expectedVersion + 1。
 *    用于解决“分布式锁 TTL 过期后两个 resume 都成功、后写覆盖先写”的丢更新问题。
 * 6. updatedAtMs：最近一次状态写入时间戳，由 StateStore 在保存成功时更新，
 *    用于排查 SUSPENDED 工单挂起时长和判断记录是否长期未被推进；
 *    注意 RUNNING 不是持久化状态（resume 中途不落库），不要用它做"卡在 RUNNING"的判断。
 *
 * 阶段 4 新增：
 * - ruleVersion：本次审核使用的法规版本号
 * - retrievedRules：RAG 召回的法规片段
 * - citedRuleIds：LLM 引用且通过合法性校验的 ruleId
 * - ragFallback：RAG 检索是否降级
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AuditState {

    private String traceId;

    private String productId;
    private String title;
    private String description;
    private String category;
    private Double price;

    private boolean ruleBlocked;
    private List<String> hitWords = new ArrayList<>();

    private AuditDecision llmDecision;
    private double llmConfidence;
    private String llmReason;
    private boolean llmFallback;

    private AuditDecision humanDecision;
    private String humanComment;
    private String reviewerId;

    private AuditDecision finalDecision;
    private AuditSource finalSource;
    private String finalReason;

    private String currentNode;
    private GraphStatus status = GraphStatus.RUNNING;
    private List<String> executionPath = new ArrayList<>();
    private long startTimeMs;

    private long version;

    /**
     * 最近一次状态写入时间戳（毫秒）。
     * 由 StateStore 在保存成功时更新，用于排查 SUSPENDED 工单的挂起时长，
     * 以及判断这条记录是否长期没有被推进。
     *
     * 不承载业务超时判定，也不用于判断"卡在 RUNNING"：
     * 引擎只在 SUSPENDED / COMPLETED / FAILED 三个终态保存，
     * resume 中途的 RUNNING 不会落库，所以持久化侧不存在 RUNNING 状态。
     */
    private long updatedAtMs;

    // ========== 阶段 4 RAG 字段 ==========
    private String ruleVersion;
    private List<RegulationChunk> retrievedRules = new ArrayList<>();
    private List<String> citedRuleIds = new ArrayList<>();
    private boolean ragFallback;

    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }

    public String getProductId() { return productId; }
    public void setProductId(String productId) { this.productId = productId; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public Double getPrice() { return price; }
    public void setPrice(Double price) { this.price = price; }

    public boolean isRuleBlocked() { return ruleBlocked; }
    public void setRuleBlocked(boolean ruleBlocked) { this.ruleBlocked = ruleBlocked; }

    public List<String> getHitWords() { return hitWords; }
    public void setHitWords(List<String> hitWords) {
        this.hitWords = hitWords == null ? new ArrayList<>() : new ArrayList<>(hitWords);
    }

    public AuditDecision getLlmDecision() { return llmDecision; }
    public void setLlmDecision(AuditDecision llmDecision) { this.llmDecision = llmDecision; }

    public double getLlmConfidence() { return llmConfidence; }
    public void setLlmConfidence(double llmConfidence) { this.llmConfidence = llmConfidence; }

    public String getLlmReason() { return llmReason; }
    public void setLlmReason(String llmReason) { this.llmReason = llmReason; }

    public boolean isLlmFallback() { return llmFallback; }
    public void setLlmFallback(boolean llmFallback) { this.llmFallback = llmFallback; }

    public AuditDecision getHumanDecision() { return humanDecision; }
    public void setHumanDecision(AuditDecision humanDecision) { this.humanDecision = humanDecision; }

    public String getHumanComment() { return humanComment; }
    public void setHumanComment(String humanComment) { this.humanComment = humanComment; }

    public String getReviewerId() { return reviewerId; }
    public void setReviewerId(String reviewerId) { this.reviewerId = reviewerId; }

    public AuditDecision getFinalDecision() { return finalDecision; }
    public void setFinalDecision(AuditDecision finalDecision) { this.finalDecision = finalDecision; }

    public AuditSource getFinalSource() { return finalSource; }
    public void setFinalSource(AuditSource finalSource) { this.finalSource = finalSource; }

    public String getFinalReason() { return finalReason; }
    public void setFinalReason(String finalReason) { this.finalReason = finalReason; }

    public String getCurrentNode() { return currentNode; }
    public void setCurrentNode(String currentNode) { this.currentNode = currentNode; }

    public GraphStatus getStatus() { return status; }
    public void setStatus(GraphStatus status) { this.status = status; }

    public List<String> getExecutionPath() { return executionPath; }
    public void setExecutionPath(List<String> executionPath) {
        this.executionPath = executionPath == null ? new ArrayList<>() : new ArrayList<>(executionPath);
    }

    public long getStartTimeMs() { return startTimeMs; }
    public void setStartTimeMs(long startTimeMs) { this.startTimeMs = startTimeMs; }

    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }

    public long getUpdatedAtMs() { return updatedAtMs; }
    public void setUpdatedAtMs(long updatedAtMs) { this.updatedAtMs = updatedAtMs; }

    public String getRuleVersion() { return ruleVersion; }
    public void setRuleVersion(String ruleVersion) { this.ruleVersion = ruleVersion; }

    public List<RegulationChunk> getRetrievedRules() { return retrievedRules; }
    public void setRetrievedRules(List<RegulationChunk> retrievedRules) {
        this.retrievedRules = retrievedRules == null ? new ArrayList<>() : new ArrayList<>(retrievedRules);
    }

    public List<String> getCitedRuleIds() { return citedRuleIds; }
    public void setCitedRuleIds(List<String> citedRuleIds) {
        this.citedRuleIds = citedRuleIds == null ? new ArrayList<>() : new ArrayList<>(citedRuleIds);
    }

    public boolean isRagFallback() { return ragFallback; }
    public void setRagFallback(boolean ragFallback) { this.ragFallback = ragFallback; }
}