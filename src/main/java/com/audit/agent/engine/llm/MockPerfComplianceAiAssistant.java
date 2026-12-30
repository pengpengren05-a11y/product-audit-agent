package com.audit.agent.engine.llm;

import com.audit.agent.model.enums.AuditDecision;
import com.audit.agent.model.response.LlmAuditOutput;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 压测专用 LLM 替身。
 *
 * 为什么用 @Profile("perf")：
 * - 默认 profile 仍使用真实 DeepSeek（LlmConfig 里的 AiServices 代理）
 * - 压测 500 并发不能打真实 LLM，用 Thread.sleep(300) 模拟 300ms 网络 I/O
 *
 * 为什么 @Primary：
 * perf profile 下同时存在真实代理 Bean 和本 Mock Bean，
 * 注入 ComplianceAiAssistant 时需要明确选择 Mock。
 */
@Component
@Primary
@Profile("perf")
public class MockPerfComplianceAiAssistant implements ComplianceAiAssistant {

    private static final long SIMULATED_IO_MS = 300L;

    @Override
    public LlmAuditOutput audit(String title, String description, String regulations) {
        try {
            // 模拟大模型网络调用耗时；虚拟线程下休眠不占用平台线程
            Thread.sleep(SIMULATED_IO_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        // 确定性返回，避免压测结果受真实模型波动影响
        return new LlmAuditOutput(
                AuditDecision.PASS,
                0.95,
                "压测模拟通过",
                List.of()
        );
    }
}