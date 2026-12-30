package com.ai.kb.agent;

import com.ai.kb.entity.AgentMessage;

import java.util.List;
import java.util.UUID;

/**
 * 一次 Agent 调用的输入上下文
 *
 * @param userId         当前用户（工具按此做数据隔离）
 * @param conversationId 会话 ID
 * @param message        本轮用户消息
 * @param history        之前的历史消息（按时间升序）
 */
public record AgentContext(UUID userId, UUID conversationId, String message, List<AgentMessage> history) {
}
