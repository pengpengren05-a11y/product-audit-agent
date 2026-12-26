package com.audit.agent.service;

import com.audit.agent.model.request.HumanReviewRequest;
import com.audit.agent.model.request.ProductAuditRequest;
import com.audit.agent.model.response.ProductAuditResponse;

/**
 * 商品审核服务。阶段 2 新增 resume 方法。
 *
 * 注意语义区分：
 * - audit() 返回的 response 可能是 COMPLETED（直接出结论）或 SUSPENDED（挂起等人工）
 * - resume() 只在 SUSPENDED 后调用，返回的一定是 COMPLETED
 * 调用方需要根据 audit() 返回的 status 决定是否要调 resume()
 */
public interface ProductAuditService {

    ProductAuditResponse audit(ProductAuditRequest request);

    ProductAuditResponse resume(String traceId, HumanReviewRequest request);
}