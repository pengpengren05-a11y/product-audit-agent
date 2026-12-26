package com.audit.agent.service.impl;

import com.audit.agent.engine.llm.ComplianceAiAssistant;
import com.audit.agent.engine.rule.RuleEngineService;
import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.enums.AuditSource;
import com.audit.agent.model.request.ProductAuditRequest;
import com.audit.agent.model.response.LlmAuditOutput;
import com.audit.agent.model.response.ProductAuditResponse;
import com.audit.agent.model.response.RuleCheckResult;
import com.audit.agent.service.ProductAuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * 商品审核主流程编排。
 *
 * 控制点：
 * 1. 规则命中 -> 立即 REJECT，不调用 LLM（Fail-Fast）
 * 2. LLM 返回后，confidence < 阈值 -> 代码层强制覆写 MANUAL
 * 3. LLM 调用异常 -> 不抛 500，降级 MANUAL + FALLBACK
 *
 * 注意：本实现是阶段 1 MVP，没有接入审批状态机、重试队列或对账；
 * 成功/失败语义仅限“本次同步审核请求的结论”。
 */
@Service
public class ProductAuditServiceImpl implements ProductAuditService {

    private static final Logger log = LoggerFactory.getLogger(ProductAuditServiceImpl.class);

    private final RuleEngineService ruleEngineService;
    private final ComplianceAiAssistant complianceAiAssistant;
    private final double confidenceThreshold;

    public ProductAuditServiceImpl(RuleEngineService ruleEngineService,
                                   ComplianceAiAssistant complianceAiAssistant,
                                   @Value("${audit.llm.confidence-threshold:0.75}")
                                   double confidenceThreshold) {
        this.ruleEngineService = ruleEngineService;
        this.complianceAiAssistant = complianceAiAssistant;
        this.confidenceThreshold = confidenceThreshold;
    }

    @Override
    public ProductAuditResponse audit(ProductAuditRequest request) {
        long start = System.currentTimeMillis();
        String traceId = UUID.randomUUID().toString();

        // 1. 规则初筛：命中即短路，禁止调用 LLM
        RuleCheckResult ruleResult = ruleEngineService.check(
                request.title(), request.description());

        if (ruleResult.blocked()) {
            long cost = System.currentTimeMillis() - start;
            log.info("audit traceId={} decision=REJECT source=RULE_ENGINE hitWords={} costTimeMs={}",
                    traceId, ruleResult.hitWords(), cost);
            return ProductAuditResponse.of(
                    traceId, AuditDecision.REJECT, AuditSource.RULE_ENGINE,
                    ruleResult.hitWords(),
                    "命中规则引擎敏感词: " + String.join(", ", ruleResult.hitWords()),
                    cost
            );
        }

        // 2. 规则未命中，调用 LLM；异常统一降级，不向外抛 500
        LlmAuditOutput llmOutput;
        try {
            llmOutput = complianceAiAssistant.audit(request.title(), request.description());
        } catch (Exception ex) {
            long cost = System.currentTimeMillis() - start;
            log.error("audit traceId={} LLM call failed, fallback to MANUAL. costTimeMs={}",
                    traceId, cost, ex);
            return ProductAuditResponse.of(
                    traceId, AuditDecision.MANUAL, AuditSource.FALLBACK,
                    List.of(),
                    "LLM 调用异常，降级人工审核",
                    cost
            );
        }

        // 防御：模型可能返回 null 或空结论，不假设结构化解析一定成功
        if (llmOutput == null || llmOutput.decision() == null) {
            long cost = System.currentTimeMillis() - start;
            log.error("audit traceId={} LLM returned null/empty output, fallback to MANUAL. costTimeMs={}",
                    traceId, cost);
            return ProductAuditResponse.of(
                    traceId, AuditDecision.MANUAL, AuditSource.FALLBACK,
                    List.of(),
                    "LLM 返回为空，降级人工审核",
                    cost
            );
        }

        // 3. 置信度闸门：低于阈值时强制 MANUAL，不采信模型结论
        AuditDecision finalDecision = llmOutput.decision();
        String finalReason = llmOutput.reason(); // 1. 新增变量接收原始理由

        if (llmOutput.confidence() < confidenceThreshold) {
            finalDecision = AuditDecision.MANUAL;
            finalReason = "[低置信度转人工] " + finalReason; // 2. 拼接前缀
            log.warn("audit traceId={} confidence={} below threshold={}, override {} -> MANUAL",
                    traceId, llmOutput.confidence(), confidenceThreshold, llmOutput.decision());
        }

        long cost = System.currentTimeMillis() - start;
        log.info("audit traceId={} decision={} source=LLM_EVALUATOR confidence={} costTimeMs={}",
                traceId, finalDecision, llmOutput.confidence(), cost);

        return ProductAuditResponse.of(
                traceId, finalDecision, AuditSource.LLM_EVALUATOR,
                List.of(),
                finalReason, // 3. 把原来的 llmOutput.reason() 换成 finalReason
                cost
        );
    }
}