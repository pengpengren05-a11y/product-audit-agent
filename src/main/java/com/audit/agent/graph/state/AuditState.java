package com.audit.agent.graph.state;

import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;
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
 *    不要加带参构造器，否则默认无参构造器消失，需要额外补注解或手写。
 * 3. llmDecision / humanDecision 可为 null：Jackson 对 null 枚举字段默认正常处理；
 *    反序列化时字符串必须是枚举名（PASS/REJECT/MANUAL），大小写敏感，
 *    Redis 里的数据只能由本项目的 ObjectMapper 写入，不要手工改。
 * 4. 集合字段用 ArrayList 初始化并在 setter 里防御 null：
 *    反序列化缺失字段时会传 null，下游 String.join 会 NPE。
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

    /**
     * 防御 null 并做拷贝：Redis 反序列化缺字段时可能传 null，
     * 下游 FinalDecisionNode 会 String.join(", ", hitWords)，
     * 这里统一转空 ArrayList。用 new ArrayList 而不是 List.of，
     * 避免后续若追加元素时抛 UnsupportedOperationException。
     */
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
}