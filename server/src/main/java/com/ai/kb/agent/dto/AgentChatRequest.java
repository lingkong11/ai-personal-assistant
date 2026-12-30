package com.ai.kb.agent.dto;

/**
 * Agent 对话请求
 *
 * @param conversationId 会话 ID；为空表示新建会话
 * @param message        用户消息
 */
public record AgentChatRequest(java.util.UUID conversationId, String message) {
}
