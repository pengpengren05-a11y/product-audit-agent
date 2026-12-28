package com.audit.agent.service.impl;

import com.audit.agent.graph.engine.GraphExecutor;
import com.audit.agent.graph.state.AuditState;
import com.audit.agent.model.request.HumanReviewRequest;
import com.audit.agent.model.request.ProductAuditRequest;
import com.audit.agent.model.response.ProductAuditResponse;
import com.audit.agent.rag.RegulationRetriever;
import com.audit.agent.service.ProductAuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * 商品审核服务实现（阶段 2）。
 *
 * 职责收窄：阶段 1 这里承担了规则+LLM编排，阶段 2 全部委托给 GraphExecutor，
 * 本类只负责：
 * 1. 生成 traceId
 * 2. 组装 AuditState（从 Request 映射）
 * 3. 调用 GraphExecutor.run / resume
 * 4. 记录审计日志（耗时、状态、路径）
 * 5. 组装 Response
 *
 * 为什么把编排移出去：
 * 状态机循环、挂起持久化、resume 校验这些逻辑放在 Service 里会越写越乱，
 * 而且难以单测（要 mock 一堆依赖）。拆到 GraphExecutor 后，
 * Service 变成薄壳，GraphExecutor 可以独立用 Mock 节点测试。
 */
@Service
public class ProductAuditServiceImpl implements ProductAuditService {

    private static final Logger log = LoggerFactory.getLogger(ProductAuditServiceImpl.class);

    private final GraphExecutor graphExecutor;
    private final RegulationRetriever regulationRetriever;

    public ProductAuditServiceImpl(GraphExecutor graphExecutor,
                                   RegulationRetriever regulationRetriever) {
        this.graphExecutor = graphExecutor;
        this.regulationRetriever = regulationRetriever;
    }


    @Override
    public ProductAuditResponse audit(ProductAuditRequest request) {
        long start = System.currentTimeMillis();
        // traceId 在 Service 生成而不是在 GraphExecutor：
        // 它是请求级身份，属于"业务入口"的职责，GraphExecutor 只消费不生成
        String traceId = UUID.randomUUID().toString();

        // 组装 state：把 Request 的所有字段搬进 AuditState。
        // 这里不设 currentNode / status / executionPath——那些由 GraphExecutor 自己初始化
        AuditState state = new AuditState();
        state.setTraceId(traceId);
        state.setProductId(request.productId());
        state.setTitle(request.title());
        state.setDescription(request.description());
        state.setCategory(request.category());
        state.setPrice(request.price());
        state.setStartTimeMs(start);
        state.setRuleVersion(regulationRetriever.currentRuleVersion());


        // 执行图。可能返回 COMPLETED（直接出结论）或 SUSPENDED（挂起等人工）
        AuditState executed = graphExecutor.run(state);
        long cost = System.currentTimeMillis() - start;

        // 结构化日志：traceId 是主键，status/finalDecision/source/path 是排查关键字段。
        // 一条日志覆盖一次审核的完整轨迹，便于 ES 之类的日志系统按 traceId 聚合
        log.info("audit traceId={} status={} finalDecision={} source={} path={} costTimeMs={}",
                traceId, executed.getStatus(), executed.getFinalDecision(),
                executed.getFinalSource(), executed.getExecutionPath(), cost);

        return ProductAuditResponse.from(executed, cost);
    }

    @Override
    public ProductAuditResponse resume(String traceId, HumanReviewRequest request) {
        // 注意：resume 不生成新 traceId，复用原来的 traceId 作为身份，
        // 这样原审核和恢复两次操作在日志里能关联起来
        AuditState resumed = graphExecutor.resume(
                traceId, request.decision(), request.comment(), request.reviewerId());

        // 耗时从首次 run 的 startTimeMs 算起，反映"整个审核周期"耗时，
        // 而不是"resume 这一次调用"耗时（后者对业务方意义不大）
        long cost = System.currentTimeMillis() - resumed.getStartTimeMs();

        log.info("resume traceId={} status={} finalDecision={} path={} costTimeMs={}",
                traceId, resumed.getStatus(), resumed.getFinalDecision(),
                resumed.getExecutionPath(), cost);

        return ProductAuditResponse.from(resumed, cost);
    }
}