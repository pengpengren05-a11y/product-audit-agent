package com.audit.agent.model.response;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 返回给调用方的引用法规摘要，只暴露 ruleId 和 lawName。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CitedRuleDto(
        @JsonProperty("ruleId") String ruleId,
        @JsonProperty("lawName") String lawName
) {
}