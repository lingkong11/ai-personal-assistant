package com.ai.kb.controller;

import com.ai.kb.dto.ApiResponse;
import com.ai.kb.dto.ChangePasswordRequest;
import com.ai.kb.dto.UpdateProfileRequest;
import com.ai.kb.entity.User;
import com.ai.kb.service.ProfileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 用户个人信息控制器：只做 HTTP 转发，业务在 {@link ProfileService}（controller 不直接依赖 repository）。
 */
@Slf4j
@RestController
@RequestMapping("/api/profile")
@RequiredArgsConstructor
public class ProfileController {

    private final ProfileService profileService;

    @GetMapping
    public ApiResponse<Map<String, Object>> getProfile(@AuthenticationPrincipal User user) {
        return ApiResponse.success(profileService.getProfile(user.getId()));
    }

    @PutMapping
    public ApiResponse<User> updateProfile(@AuthenticationPrincipal User user,
                                           @RequestBody UpdateProfileRequest request) {
        return ApiResponse.success(profileService.updateProfile(user.getId(), request));
    }

    @PutMapping("/password")
    public ApiResponse<Void> changePassword(@AuthenticationPrincipal User user,
                                            @RequestBody ChangePasswordRequest request) {
        profileService.changePassword(user.getId(), request);
        return ApiResponse.success(null);
    }

    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> getUserStats(@AuthenticationPrincipal User user) {
        Map<String, Object> stats = new LinkedHashMap<>();
        // TODO: 从相关 Service 获取统计数据（知识库数 / 文档数 / 问答次数 / 最近活动）
        stats.put("knowledgeBaseCount", 0);
        stats.put("documentCount", 0);
        stats.put("chatCount", 0);
        stats.put("lastActivityAt", user.getLastLoginAt());
        return ApiResponse.success(stats);
    }
}
