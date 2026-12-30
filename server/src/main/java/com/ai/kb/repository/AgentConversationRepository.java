package com.ai.kb.repository;

import com.ai.kb.entity.AgentConversation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentConversationRepository extends JpaRepository<AgentConversation, UUID> {

    Optional<AgentConversation> findByIdAndUserId(UUID id, UUID userId);

    List<AgentConversation> findByUserIdOrderByUpdatedAtDesc(UUID userId);
}
