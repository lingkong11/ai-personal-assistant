package com.ai.kb.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Agent 对话消息
 *
 * toolSteps / sources 以 JSON 文本保存，便于前端回放「工具调用轨迹」与引用来源。
 */
@Data
@Entity
@Table(name = "agent_message")
public class AgentMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;

    /** USER / ASSISTANT */
    @Column(nullable = false, length = 20)
    private String role;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    /** 工具调用轨迹（JSON 数组），仅 ASSISTANT 消息有值 */
    @Column(name = "tool_steps", columnDefinition = "TEXT")
    private String toolSteps;

    /** 引用来源（JSON 数组），仅 ASSISTANT 消息有值 */
    @Column(columnDefinition = "TEXT")
    private String sources;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        this.createdAt = LocalDateTime.now();
    }
}
