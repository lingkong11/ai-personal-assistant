package com.ai.kb.agent;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * Agent 大模型配置（Spring AI Alibaba / DashScope）。
 *
 * 说明：spring-ai-alibaba-starter-dashscope 自带的自动装配要求必须配置 API Key，
 * 否则启动时报「DashScope API key must be set」。为了让项目在「没有 Key」时也能启动
 * （自动切换到 Mock 规则引擎），application.yml 里排除了这些自动装配，改由这里按条件手动装配。
 */
@Slf4j
@Configuration
public class AgentModelConfig {

    @Bean
    @Conditional(DashScopeKeyPresentCondition.class)
    public ChatModel dashScopeChatModel(
            @Value("${assistant.dashscope.api-key}") String apiKey,
            @Value("${assistant.dashscope.model:qwen-plus}") String model,
            @Value("${assistant.dashscope.temperature:0.7}") Double temperature) {

        DashScopeApi dashScopeApi = DashScopeApi.builder()
                .apiKey(apiKey)
                .build();
        DashScopeChatOptions options = DashScopeChatOptions.builder()
                .withModel(model)
                .withTemperature(temperature)
                .build();

        log.info("[Agent] DashScope ChatModel 已装配，model:{}", model);
        return DashScopeChatModel.builder()
                .dashScopeApi(dashScopeApi)
                .defaultOptions(options)
                .build();
    }
}
