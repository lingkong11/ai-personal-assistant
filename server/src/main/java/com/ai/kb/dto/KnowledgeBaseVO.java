package com.ai.kb.dto;

import com.ai.kb.entity.KnowledgeBase;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 知识库视图对象（基本信息 + 当前用户权限级别）。
 * 从 KnowledgeBaseController 的内部 DTO 移出（controller 包只放 *Controller 类，见 docs/ARCH-SPEC.md）。
 */
public record KnowledgeBaseVO(
        UUID id,
        String name,
        String description,
        UUID ownerId,
        UUID categoryId,
        String embeddingModel,
        Integer chunkSize,
        Integer chunkOverlap,
        String status,
        Integer documentCount,
        Integer chunkCount,
        String permissionLevel,  // OWNER / EDITOR / VIEWER
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public KnowledgeBaseVO(KnowledgeBase kb, String permissionLevel) {
        this(
                kb.getId(), kb.getName(), kb.getDescription(),
                kb.getOwnerId(), kb.getCategoryId(),
                kb.getEmbeddingModel(), kb.getChunkSize(), kb.getChunkOverlap(),
                kb.getStatus(), kb.getDocumentCount(), kb.getChunkCount(),
                permissionLevel,
                kb.getCreatedAt(), kb.getUpdatedAt()
        );
    }
}
