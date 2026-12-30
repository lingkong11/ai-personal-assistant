package com.ai.kb.agent;

import com.ai.kb.agent.dto.AgentChatRequest;
import com.ai.kb.agent.dto.AgentChatResponse;
import com.ai.kb.entity.AgentConversation;
import com.ai.kb.entity.AgentMessage;
import com.ai.kb.repository.AgentConversationRepository;
import com.ai.kb.repository.AgentMessageRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Agent 服务：负责会话/消息持久化、历史上下文加载、推理引擎选择。
 *
 * 推理引擎按 @Order 选择第一个 available() 为 true 的实现：
 * 1. SpringAiAgentBrain（配置了 DashScope API Key）
 * 2. MockAgentBrain（本地规则引擎兜底）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentService {

    /** 传给模型的历史消息条数上限 */
    private static final int HISTORY_LIMIT = 10;
    /** 会话标题截断长度 */
    private static final int TITLE_LENGTH = 30;

    private final AgentConversationRepository conversationRepository;
    private final AgentMessageRepository messageRepository;
    private final List<AgentBrain> brains;
    private final AgentTrace trace;
    private final ObjectMapper objectMapper;

    @Transactional
    public AgentChatResponse chat(UUID userId, AgentChatRequest request) {
        if (request == null || request.message() == null || request.message().isBlank()) {
            throw new IllegalArgumentException("消息内容不能为空");
        }
        String message = request.message().strip();
        AgentConversation conversation = resolveConversation(userId, request.conversationId(), message);
        List<AgentMessage> history = loadHistory(conversation.getId());

        saveMessage(conversation, "USER", message, null, null);

        AgentBrain brain = null;
        AgentBrain.AgentAnswer answer = null;
        trace.clear();
        try {
            // 按 @Order 依次尝试可用引擎：大模型调用失败（网络/额度/Key 无效）时自动降级到下一个
            for (AgentBrain candidate : brains) {
                if (!candidate.available()) {
                    continue;
                }
                try {
                    trace.clear();
                    answer = candidate.respond(
                            new AgentContext(userId, conversation.getId(), message, history));
                    brain = candidate;
                    break;
                } catch (Exception e) {
                    log.warn("[Agent] 引擎 {} 调用失败，尝试降级: {}", candidate.name(), e.getMessage());
                }
            }
            if (answer == null) {
                throw new IllegalStateException("所有 Agent 推理引擎均不可用或调用失败");
            }

            List<AgentTrace.ToolStep> steps = trace.steps();
            List<AgentTrace.SourceRef> sources = trace.sources();

            saveMessage(conversation, "ASSISTANT", answer.answer(), toJson(steps), toJson(sources));
            conversation.setMessageCount((conversation.getMessageCount() == null ? 0 : conversation.getMessageCount()) + 2);
            conversationRepository.save(conversation);

            log.info("[Agent] user:{} conversation:{} mode:{} steps:{} sources:{}",
                    userId, conversation.getId(), brain.name(), steps.size(), sources.size());
            return new AgentChatResponse(conversation.getId(), answer.answer(), brain.name(), answer.model(),
                    steps, sources);
        } finally {
            trace.clear();
        }
    }

    public List<AgentConversation> listConversations(UUID userId) {
        return conversationRepository.findByUserIdOrderByUpdatedAtDesc(userId);
    }

    public List<AgentMessage> listMessages(UUID userId, UUID conversationId) {
        AgentConversation conversation = conversationRepository.findByIdAndUserId(conversationId, userId)
                .orElseThrow(() -> new IllegalArgumentException("会话不存在或无权访问"));
        return messageRepository.findByConversationIdOrderByCreatedAtAsc(conversation.getId());
    }

    @Transactional
    public void deleteConversation(UUID userId, UUID conversationId) {
        AgentConversation conversation = conversationRepository.findByIdAndUserId(conversationId, userId)
                .orElseThrow(() -> new IllegalArgumentException("会话不存在或无权访问"));
        messageRepository.deleteByConversationId(conversation.getId());
        conversationRepository.delete(conversation);
        log.info("[Agent] 删除会话 user:{} conversation:{}", userId, conversationId);
    }

    private AgentConversation resolveConversation(UUID userId, UUID conversationId, String firstMessage) {
        if (conversationId != null) {
            return conversationRepository.findByIdAndUserId(conversationId, userId)
                    .orElseThrow(() -> new IllegalArgumentException("会话不存在或无权访问"));
        }
        AgentConversation conversation = new AgentConversation();
        conversation.setUserId(userId);
        conversation.setTitle(firstMessage.length() > TITLE_LENGTH
                ? firstMessage.substring(0, TITLE_LENGTH) + "…" : firstMessage);
        return conversationRepository.save(conversation);
    }

    private List<AgentMessage> loadHistory(UUID conversationId) {
        List<AgentMessage> recent = messageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(conversationId);
        List<AgentMessage> ascending = recent.stream()
                .sorted(Comparator.comparing(AgentMessage::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        if (ascending.size() <= HISTORY_LIMIT) {
            return ascending;
        }
        return ascending.subList(ascending.size() - HISTORY_LIMIT, ascending.size());
    }

    private void saveMessage(AgentConversation conversation, String role, String content,
                             String toolSteps, String sources) {
        AgentMessage message = new AgentMessage();
        message.setConversationId(conversation.getId());
        message.setRole(role);
        message.setContent(content);
        message.setToolSteps(toolSteps);
        message.setSources(sources);
        messageRepository.save(message);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            log.warn("[Agent] JSON 序列化失败: {}", e.getMessage());
            return null;
        }
    }
}
