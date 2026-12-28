package com.audit.agent.rag.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 法规知识库检索片段。
 * 使用 record，Jackson 通过 @JsonProperty 反序列化，不依赖 -parameters 编译参数。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RegulationChunk(
        @JsonProperty("ruleId") String ruleId,
        @JsonProperty("lawName") String lawName,
        @JsonProperty("category") String category,
        @JsonProperty("content") String content,
        @JsonProperty("ruleVersion") String ruleVersion
) {
}