package com.ai.kb.service;

import com.ai.kb.dto.ChangePasswordRequest;
import com.ai.kb.dto.UpdateProfileRequest;
import com.ai.kb.entity.User;
import com.ai.kb.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 个人信息服务：查看/更新资料、修改密码。
 * 从 ProfileController 下沉而来（分层规范：controller 不直接依赖 repository）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProfileService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public Map<String, Object> getProfile(UUID userId) {
        User user = require(userId);
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", user.getId());
        profile.put("username", user.getUsername());
        profile.put("email", user.getEmail());
        profile.put("role", user.getRole());
        profile.put("status", user.getStatus());
        profile.put("createdAt", user.getCreatedAt());
        profile.put("lastLoginAt", user.getLastLoginAt());
        return profile;
    }

    @Transactional
    public User updateProfile(UUID userId, UpdateProfileRequest request) {
        User user = require(userId);
        if (request.getEmail() != null && !request.getEmail().isBlank()) {
            if (userRepository.findByEmail(request.getEmail())
                    .filter(u -> !u.getId().equals(userId)).isPresent()) {
                throw new IllegalArgumentException("邮箱已被其他用户使用");
            }
            user.setEmail(request.getEmail());
        }
        if (request.getUsername() != null && !request.getUsername().isBlank()) {
            if (userRepository.findByUsername(request.getUsername())
                    .filter(u -> !u.getId().equals(userId)).isPresent()) {
                throw new IllegalArgumentException("用户名已被其他用户使用");
            }
            user.setUsername(request.getUsername());
        }
        return userRepository.save(user);
    }

    @Transactional
    public void changePassword(UUID userId, ChangePasswordRequest request) {
        User user = require(userId);
        if (request.getOldPassword() == null
                || !passwordEncoder.matches(request.getOldPassword(), user.getPassword())) {
            throw new IllegalArgumentException("旧密码不正确");
        }
        if (request.getNewPassword() == null || request.getNewPassword().length() < 6) {
            throw new IllegalArgumentException("新密码长度不能少于6位");
        }
        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);
    }

    private User require(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("用户不存在"));
    }
}
