package com.audit.agent.config;

import com.audit.agent.engine.llm.ComplianceAiAssistant;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 把 LangChain4j 的声明式 AI 接口注册成 Spring Bean。
 *
 * 背景：
 * ComplianceAiAssistant 是接口，没有实现类。AiServices 会在运行时生成动态代理，
 * 把方法调用映射成一次 LLM 请求，并按返回类型做结构化解析。
 * 没有这个 @Bean，Service 层构造器注入会报 No qualifying bean。
 *
 * 注意：
 * - 接口上加 @Component/@Service 无效，必须显式用 @Bean 暴露代理。
 * - 这里显式限定 auditChatModel，避免以后加了别的 ChatModel Bean 造成歧义。
 */
@Configuration
public class AiServiceConfig {

    @Bean
    public ComplianceAiAssistant complianceAiAssistant(
            @Qualifier("auditChatModel") ChatModel auditChatModel) {
        return AiServices.builder(ComplianceAiAssistant.class)
                .chatModel(auditChatModel)
                .build();
    }
}
