package com.audit.agent.controller;

import com.audit.agent.model.request.ProductAuditRequest;
import com.audit.agent.model.response.ProductAuditResponse;
import com.audit.agent.service.ProductAuditService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商品审核入口。只做参数校验和委托，不包含业务逻辑。
 */
@RestController
@RequestMapping("/api/product-audit")
public class ProductAuditController {

    private final ProductAuditService productAuditService;

    public ProductAuditController(ProductAuditService productAuditService) {
        this.productAuditService = productAuditService;
    }

    @PostMapping
    public ResponseEntity<ProductAuditResponse> audit(
            @Valid @RequestBody ProductAuditRequest request) {
        return ResponseEntity.ok(productAuditService.audit(request));
    }
}