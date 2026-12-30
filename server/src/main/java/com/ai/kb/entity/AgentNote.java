package com.ai.kb.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 个人笔记（Agent 可通过 save_note / search_notes / list_notes 工具读写）
 */
@Data
@Entity
@Table(name = "agent_note")
public class AgentNote {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    /** 逗号分隔的标签，如 "工作,待办" */
    @Column(length = 200)
    private String tags;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        this.createdAt = LocalDateTime.now();
    }
}
