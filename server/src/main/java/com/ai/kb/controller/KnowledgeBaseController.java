package com.ai.kb.controller;

import com.ai.kb.dto.ApiResponse;
import com.ai.kb.dto.GrantPermissionRequest;
import com.ai.kb.dto.KnowledgeBaseVO;
import com.ai.kb.entity.KnowledgeBase;
import com.ai.kb.entity.KnowledgeBasePermission;
import com.ai.kb.entity.User;
import com.ai.kb.service.KbPermissionService;
import com.ai.kb.service.KnowledgeBaseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * 知识库管理控制器
 * 
 * 所有接口均需登录认证（SecurityConfig 配置）。
 * 权限说明：
 * - 创建/查询/更新/删除：根据业务规则校验
 * - /permissions/**：属主专属操作
 */
@Slf4j
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeBaseController {

    private final KnowledgeBaseService knowledgeBaseService;
    private final KbPermissionService permissionService;

    // ═══════════════════════════════════════════════════════════════
    // 知识库 CRUD
    // ═══════════════════════════════════════════════════════════════

    /**
     * 获取当前用户可访问的所有知识库
     * GET /api/knowledge
     */
    @GetMapping
    public ResponseEntity<ApiResponse<List<KnowledgeBase>>> findAccessible(
            @AuthenticationPrincipal User user) {

        List<KnowledgeBase> list = knowledgeBaseService.findAccessible(user.getId());
        return ResponseEntity.ok(ApiResponse.success(list));
    }

    /**
     * 获取知识库详情（含权限级别）
     * GET /api/knowledge/{id}
     */
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<KnowledgeBaseVO>> findById(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user) {

        KnowledgeBase kb = knowledgeBaseService.findById(id, user.getId());
        String permissionLevel = permissionService.getPermissionLevel(id, user.getId());

        KnowledgeBaseVO vo = new KnowledgeBaseVO(kb, permissionLevel);
        return ResponseEntity.ok(ApiResponse.success(vo));
    }

    /**
     * 创建知识库
     * POST /api/knowledge
     */
    @PostMapping
    public ResponseEntity<ApiResponse<KnowledgeBase>> create(
            @RequestBody KnowledgeBase kb,
            @AuthenticationPrincipal User user) {

        log.info("[KB Controller] POST /api/knowledge - user: {}, name: {}",
                user.getUsername(), kb.getName());
        KnowledgeBase created = knowledgeBaseService.create(kb, user.getId());
        return ResponseEntity.ok(ApiResponse.success(created));
    }

    /**
     * 更新知识库
     * PUT /api/knowledge/{id}
     */
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<KnowledgeBase>> update(
            @PathVariable UUID id,
            @RequestBody KnowledgeBase kb,
            @AuthenticationPrincipal User user) {

        KnowledgeBase updated = knowledgeBaseService.update(id, kb, user.getId());
        return ResponseEntity.ok(ApiResponse.success(updated));
    }

    /**
     * 删除知识库（仅属主）
     * DELETE /api/knowledge/{id}
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user) {

        knowledgeBaseService.delete(id, user.getId());
        return ResponseEntity.ok(ApiResponse.success());
    }

    // ═══════════════════════════════════════════════════════════════
    // 权限管理（属主专属）
    // ═══════════════════════════════════════════════════════════════

    /**
     * 获取知识库权限列表（属主）
     * GET /api/knowledge/{id}/permissions
     */
    @GetMapping("/{id}/permissions")
    public ResponseEntity<ApiResponse<List<KnowledgeBasePermission>>> getPermissions(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user) {

        List<KnowledgeBasePermission> permissions =
                permissionService.getPermissions(id, user.getId());
        return ResponseEntity.ok(ApiResponse.success(permissions));
    }

    /**
     * 授予/更新权限（属主）
     * POST /api/knowledge/{id}/permissions
     */
    @PostMapping("/{id}/permissions")
    public ResponseEntity<ApiResponse<Void>> grantPermission(
            @PathVariable UUID id,
            @RequestBody GrantPermissionRequest request,
            @AuthenticationPrincipal User user) {

        permissionService.grantPermission(
                id,
                request.userId(),
                request.permission(),
                user.getId()
        );
        return ResponseEntity.ok(ApiResponse.success());
    }

    /**
     * 撤销权限（属主）
     * DELETE /api/knowledge/{id}/permissions/{userId}
     */
    @DeleteMapping("/{id}/permissions/{targetUserId}")
    public ResponseEntity<ApiResponse<Void>> revokePermission(
            @PathVariable UUID id,
            @PathVariable UUID targetUserId,
            @AuthenticationPrincipal User user) {

        permissionService.revokePermission(id, targetUserId, user.getId());
        return ResponseEntity.ok(ApiResponse.success());
    }
}
