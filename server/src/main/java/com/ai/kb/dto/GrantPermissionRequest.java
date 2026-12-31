package com.ai.kb.dto;

import com.ai.kb.entity.KnowledgeBasePermission;

import java.util.UUID;

/** 授权请求 DTO（把知识库的 EDITOR / VIEWER 权限授予某个用户）。 */
public record GrantPermissionRequest(
        UUID userId,
        KnowledgeBasePermission.Permission permission
) {
}
