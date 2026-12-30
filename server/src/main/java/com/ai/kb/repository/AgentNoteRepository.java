package com.ai.kb.repository;

import com.ai.kb.entity.AgentNote;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentNoteRepository extends JpaRepository<AgentNote, UUID> {

    List<AgentNote> findByUserIdOrderByCreatedAtDesc(UUID userId);

    List<AgentNote> findByUserIdAndContentContainingIgnoreCaseOrderByCreatedAtDesc(UUID userId, String keyword);

    Optional<AgentNote> findByIdAndUserId(UUID id, UUID userId);
}
