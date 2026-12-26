package com.audit.agent.config;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * DeepSeek 的 OpenAI 兼容配置。
 *
 * 注意：
 * - apiKey 没有默认值，必须由环境变量 DEEPSEEK_API_KEY 注入；
 *   未设置时启动失败，这是有意为之的安全红线。
 * - responseFormat("json_object") 依赖模型侧支持；
 *   DeepSeek 官方要求同时在 prompt 中包含 "json" 字样和示例，
 *   否则可能返回空白内容。本方案在 SystemMessage 中已包含相关约束。
 */
@Configuration
public class LlmConfig {

    @Value("${audit.llm.api-key}")
    private String apiKey;

    @Value("${audit.llm.base-url:https://api.deepseek.com}")
    private String baseUrl;

    @Value("${audit.llm.model-name:deepseek-chat}")
    private String modelName;

    @Value("${audit.llm.temperature:0.1}")
    private Double temperature;

    @Value("${audit.llm.timeout-seconds:15}")
    private Integer timeoutSeconds;

    @Bean
    public ChatModel auditChatModel() {
        return OpenAiChatModel.builder()
                .apiKey(apiKey)
                .baseUrl(baseUrl)
                .modelName(modelName)
                .temperature(temperature)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .responseFormat("json_object")
                .maxRetries(0)
                .logRequests(false)
                .maxTokens(512)
                .logResponses(false)
                .build();
    }
}
