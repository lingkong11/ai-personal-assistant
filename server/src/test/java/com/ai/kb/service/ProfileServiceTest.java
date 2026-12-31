package com.ai.kb.service;

import com.ai.kb.dto.ChangePasswordRequest;
import com.ai.kb.dto.UpdateProfileRequest;
import com.ai.kb.entity.User;
import com.ai.kb.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProfileServiceTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private PasswordEncoder passwordEncoder;

    private ProfileService service;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new ProfileService(userRepository, passwordEncoder);
    }

    private User user() {
        User u = new User();
        u.setId(userId);
        u.setUsername("alice");
        u.setEmail("alice@test.com");
        u.setPassword("encoded-old");
        return u;
    }

    @Test
    @DisplayName("更新资料：邮箱被其他用户占用 → 400 业务错误")
    void updateProfile_duplicateEmail_rejected() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user()));
        User other = user();
        other.setId(UUID.randomUUID());
        when(userRepository.findByEmail("taken@test.com")).thenReturn(Optional.of(other));

        UpdateProfileRequest req = new UpdateProfileRequest();
        req.setEmail("taken@test.com");

        assertThrows(IllegalArgumentException.class, () -> service.updateProfile(userId, req));
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("更新资料：用户名重复 → 400；邮箱/用户名与本人相同 → 允许保存")
    void updateProfile_duplicateUsername_rejected() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user()));
        User other = user();
        other.setId(UUID.randomUUID());
        when(userRepository.findByUsername("bob")).thenReturn(Optional.of(other));

        UpdateProfileRequest req = new UpdateProfileRequest();
        req.setUsername("bob");
        assertThrows(IllegalArgumentException.class, () -> service.updateProfile(userId, req));

        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user()));
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        UpdateProfileRequest same = new UpdateProfileRequest();
        same.setUsername("alice");
        assertEquals("alice", service.updateProfile(userId, same).getUsername());
    }

    @Test
    @DisplayName("修改密码：旧密码不正确 → 400；新密码过短 → 400；正确则加密后保存")
    void changePassword_rules() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user()));
        when(passwordEncoder.matches("wrong", "encoded-old")).thenReturn(false);
        when(passwordEncoder.matches("old-123", "encoded-old")).thenReturn(true);
        when(passwordEncoder.encode("newpass1")).thenReturn("encoded-new");

        ChangePasswordRequest wrongOld = new ChangePasswordRequest();
        wrongOld.setOldPassword("wrong");
        wrongOld.setNewPassword("newpass1");
        assertThrows(IllegalArgumentException.class, () -> service.changePassword(userId, wrongOld));

        ChangePasswordRequest tooShort = new ChangePasswordRequest();
        tooShort.setOldPassword("old-123");
        tooShort.setNewPassword("123");
        assertThrows(IllegalArgumentException.class, () -> service.changePassword(userId, tooShort));

        ChangePasswordRequest ok = new ChangePasswordRequest();
        ok.setOldPassword("old-123");
        ok.setNewPassword("newpass1");
        service.changePassword(userId, ok);
        verify(userRepository).save(any());
    }

    @Test
    @DisplayName("资料查询：用户不存在 → 业务错误")
    void getProfile_unknownUser_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.empty());
        assertThrows(RuntimeException.class, () -> service.getProfile(userId));
    }
}