package com.ai.kb.agent;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * 条件：配置了非空的 assistant.dashscope.api-key 时才装配 DashScope ChatModel。
 *
 * 用自定义 Condition 而不是 @ConditionalOnProperty，是因为后者会把「属性存在但为空字符串」
 * 也当作满足条件（application.yml 里用 ${DASHSCOPE_API_KEY:} 占位时就是空串）。
 */
public class DashScopeKeyPresentCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String apiKey = context.getEnvironment().getProperty("assistant.dashscope.api-key");
        return apiKey != null && !apiKey.isBlank();
    }
}
