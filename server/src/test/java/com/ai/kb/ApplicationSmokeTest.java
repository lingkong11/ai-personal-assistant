package com.ai.kb;

import com.ai.kb.agent.AgentService;
import com.ai.kb.agent.MockAgentBrain;
import com.ai.kb.agent.SpringAiAgentBrain;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 上下文冒烟测试：用 H2 内存库启动完整的 Spring 上下文。
 *
 * 验证：
 * - Spring Boot 3.4 + Java 21 + Spring AI Alibaba 依赖下，所有 Bean 可以正常装配（含 JPA 实体建表）
 * - 未配置 DASHSCOPE_API_KEY 时不会因缺失 Key 而启动失败，Agent 自动回落到 Mock 引擎
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:h2:mem:kb;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.hikari.connection-init-sql=SELECT 1",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "minio.auto-create-bucket=false"
})
class ApplicationSmokeTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private AgentService agentService;

    @Autowired
    private MockAgentBrain mockAgentBrain;

    @Autowired
    private SpringAiAgentBrain springAiAgentBrain;

    @Test
    @DisplayName("Spring 上下文可启动，Agent 相关 Bean 装配成功")
    void contextLoads() {
        assertNotNull(context);
        assertNotNull(agentService);
        assertNotNull(mockAgentBrain);
        assertNotNull(springAiAgentBrain);
    }

    @Test
    @DisplayName("未配置 DashScope Key 时 SpringAiAgentBrain 不可用，Mock 引擎可用")
    void mockBrainIsFallbackWithoutApiKey() {
        assertTrue(mockAgentBrain.available());
        assertFalse(springAiAgentBrain.available());
    }
}
