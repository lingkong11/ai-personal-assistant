package com.ai.kb.repository;

import com.ai.kb.entity.AgentMessage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AgentMessageRepository extends JpaRepository<AgentMessage, UUID> {

    List<AgentMessage> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);

    /** 最近 N 条消息（倒序返回），用于拼装多轮对话上下文 */
    List<AgentMessage> findTop20ByConversationIdOrderByCreatedAtDesc(UUID conversationId);

    void deleteByConversationId(UUID conversationId);
}
