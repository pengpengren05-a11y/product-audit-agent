package com.audit.agent.service;

import com.audit.agent.model.request.ProductAuditRequest;
import com.audit.agent.model.response.ProductAuditResponse;

public interface ProductAuditService {

    ProductAuditResponse audit(ProductAuditRequest request);
}