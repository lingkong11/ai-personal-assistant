package com.ai.kb.controller;

import com.ai.kb.agent.AgentService;
import com.ai.kb.agent.dto.AgentChatRequest;
import com.ai.kb.agent.dto.AgentChatResponse;
import com.ai.kb.dto.ApiResponse;
import com.ai.kb.entity.AgentConversation;
import com.ai.kb.entity.AgentMessage;
import com.ai.kb.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * AI 个人助理（Agent）接口
 *
 * - POST   /api/agent/chat                        与助理对话（自动选择 Spring AI Alibaba / Mock 引擎）
 * - GET    /api/agent/conversations               我的会话列表
 * - GET    /api/agent/conversations/{id}/messages 会话消息（含工具调用轨迹与来源）
 * - DELETE /api/agent/conversations/{id}          删除会话
 */
@Slf4j
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final AgentService agentService;

    @PostMapping("/chat")
    public ResponseEntity<ApiResponse<AgentChatResponse>> chat(
            @RequestBody AgentChatRequest request,
            @AuthenticationPrincipal User user) {
        log.info("[Agent Controller] POST /api/agent/chat user:{}", user.getUsername());
        return ResponseEntity.ok(ApiResponse.success(agentService.chat(user.getId(), request)));
    }

    @GetMapping("/conversations")
    public ResponseEntity<ApiResponse<List<AgentConversation>>> conversations(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(ApiResponse.success(agentService.listConversations(user.getId())));
    }

    @GetMapping("/conversations/{id}/messages")
    public ResponseEntity<ApiResponse<List<AgentMessage>>> messages(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user) {
        return ResponseEntity.ok(ApiResponse.success(agentService.listMessages(user.getId(), id)));
    }

    @DeleteMapping("/conversations/{id}")
    public ResponseEntity<ApiResponse<Void>> deleteConversation(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user) {
        agentService.deleteConversation(user.getId(), id);
        return ResponseEntity.ok(ApiResponse.success());
    }
}
