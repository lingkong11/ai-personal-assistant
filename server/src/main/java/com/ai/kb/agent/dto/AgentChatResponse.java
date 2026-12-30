package com.ai.kb.agent.dto;

import com.ai.kb.agent.AgentTrace;

import java.util.List;
import java.util.UUID;

/**
 * Agent 对话响应
 *
 * @param conversationId 会话 ID（前端后续请求带回来即可延续多轮对话）
 * @param answer         Agent 回答
 * @param mode           实际使用的推理模式：spring-ai-alibaba / mock
 * @param model          模型名（mock 模式下为 "mock"）
 * @param steps          工具调用轨迹
 * @param sources        知识库检索命中的来源
 */
public record AgentChatResponse(
        UUID conversationId,
        String answer,
        String mode,
        String model,
        List<AgentTrace.ToolStep> steps,
        List<AgentTrace.SourceRef> sources
) {
}
