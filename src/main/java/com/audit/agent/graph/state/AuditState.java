package com.audit.agent.graph.state;

import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;

import java.util.ArrayList;
import java.util.List;

/**
 * 图执行上下文，一次审核请求的完整状态载体。
 *
 * 为什么用普通类不用 record：
 * 节点在执行过程中要不断往同一份 state 里写中间产物（规则结果 -> LLM 结果 -> 人工结果），
 * record 字段不可变，每写一个字段就要造新对象，ExecutionPath 追加也会变得很别扭。
 * 这里状态是「一份可变对象被引擎在内存里传递」，不是跨线程共享的不可变值。
 *
 * 字段分组说明：
 * 1. 身份/入参：traceId、商品字段 —— 由 Service 创建时写入，节点只读
 * 2. 规则产物：ruleBlocked、hitWords —— RuleCheckNode 写
 * 3. LLM 产物：llmDecision、llmConfidence、llmReason、llmFallback —— LlmEvaluateNode 写
 * 4. 人工产物：humanDecision、humanComment、reviewerId —— GraphExecutor.resume 写
 * 5. 终审产物：finalDecision、finalSource、finalReason —— FinalDecisionNode 写
 * 6. 引擎元数据：currentNode、status、executionPath、startTimeMs —— GraphExecutor 写
 *
 * 注意：所有集合字段对外都做了防御性替换（setter 里 null 转空集合），
 * 因为下游有 state.getHitWords() 直接 join 的场景，null 会导致 NPE。
 */
public class AuditState {

    /** 请求链路唯一标识。Service 生成，全链路日志和 resume 定位都用它 */
    private String traceId;

    // ========== 商品入参字段（Service 创建时写入，节点只读） ==========
    private String productId;
    private String title;
    private String description;
    private String category;
    private Double price;

    // ========== 规则产物（RuleCheckNode 写入，路由和 FinalDecisionNode 读取） ==========
    /** 是否命中硬规则敏感词。true 时 rule_check 路由直接去 final_decision，跳过 LLM */
    private boolean ruleBlocked;
    /** 命中的敏感词列表。FinalDecisionNode 拼接进 finalReason */
    private List<String> hitWords = new ArrayList<>();

    // ========== LLM 产物（LlmEvaluateNode 写入，ConfidenceGateNode 路由读取） ==========
    /** LLM 给出的决策。null 表示 LLM 未成功产出（异常/空返回走 fallback 分支） */
    private AuditDecision llmDecision;
    /** LLM 置信度。fallback 路径下被设为 0.0，确保 confidence_gate 路由到 human_review */
    private double llmConfidence;
    private String llmReason;
    /**
     * LLM 降级标记。
     * true 时即使 llmDecision 是 PASS 也不能放行，confidence_gate 必须走 human_review。
     * 这是 Fail-Safe 的关键：异常路径不能因为字段默认值恰好是 PASS 而被放行。
     */
    private boolean llmFallback;

    // ========== 人工产物（GraphExecutor.resume 注入，HumanReviewNode 和 FinalDecisionNode 读取） ==========
    /** 人工结论。null 表示还没人工介入，HumanReviewNode 据此触发 interrupt */
    private AuditDecision humanDecision;
    private String humanComment;
    private String reviewerId;

    // ========== 终审产物（FinalDecisionNode 写入，Service 组装响应时读取） ==========
    private AuditDecision finalDecision;
    private AuditSource finalSource;
    private String finalReason;

    // ========== 引擎元数据（GraphExecutor 独占写入，节点只读 currentNode 做日志用） ==========
    /** 当前执行到哪个节点。挂起时它指向挂起点，resume 从这里往下走 */
    private String currentNode;
    /** 图状态。节点不能改，只能由 GraphExecutor 改 */
    private GraphStatus status = GraphStatus.RUNNING;
    /** 节点执行轨迹，按进入顺序追加。用于排查"到底走了哪些节点"和测试断言 */
    private List<String> executionPath = new ArrayList<>();
    /** 起始时间戳。用于计算总耗时，resume 场景下从首次 run 算起 */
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
     * 防御 null：下游 FinalDecisionNode 会 String.join(", ", hitWords)，
     * 若外部误传 null 会 NPE。这里统一转成空 ArrayList 而不是 null。
     * 用 new ArrayList 而不是 List.of，避免后续如果再追加元素时抛 UnsupportedOperationException。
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
    /** 同 hitWords，防御 null，避免下游 List.copyOf(NPE) 或迭代 NPE */
    public void setExecutionPath(List<String> executionPath) {
        this.executionPath = executionPath == null ? new ArrayList<>() : new ArrayList<>(executionPath);
    }

    public long getStartTimeMs() { return startTimeMs; }
    public void setStartTimeMs(long startTimeMs) { this.startTimeMs = startTimeMs; }
}