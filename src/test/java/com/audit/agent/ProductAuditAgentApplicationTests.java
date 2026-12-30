package com.audit.agent;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Spring 上下文冒烟测试。
 *
 * 提供 DEEPSEEK_API_KEY=dummy 只是为了满足 application.yml 中 ${DEEPSEEK_API_KEY} 的占位符解析；
 * 这个测试只验证 Bean 装配，不调用真实 DeepSeek。
 * 不要把真实 key 写进测试代码。
 */
@SpringBootTest(properties = {
        "DEEPSEEK_API_KEY=dummy"
})
class ProductAuditAgentApplicationTests {

    @Test
    void contextLoads() {
    }
}