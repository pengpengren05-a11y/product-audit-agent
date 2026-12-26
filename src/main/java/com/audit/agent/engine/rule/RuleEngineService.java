package com.audit.agent.engine.rule;

import com.audit.agent.model.response.RuleCheckResult;

/**
 * 规则引擎抽象。主流程只依赖这个接口，不关心底层是 DFA 还是其他实现。
 */
public interface RuleEngineService {

    /**
     * 对商品文案做硬规则初筛。
     *
     * @param title       商品标题，调用方传入原始文本
     * @param description 商品描述，调用方传入原始文本
     * @return blocked=true 时必须短路，禁止调用 LLM
     */
    RuleCheckResult check(String title, String description);
}