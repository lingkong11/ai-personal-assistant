package com.ai.kb.controller;

import com.ai.kb.dto.ApiResponse;
import com.ai.kb.entity.AgentNote;
import com.ai.kb.entity.User;
import com.ai.kb.service.AgentNoteService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * 个人笔记接口（Agent 的笔记工具与这里共用 AgentNoteService）
 *
 * - GET    /api/notes            我的笔记列表（可按 keyword 过滤）
 * - POST   /api/notes            新建笔记
 * - DELETE /api/notes/{id}       删除笔记
 */
@Slf4j
@RestController
@RequestMapping("/api/notes")
@RequiredArgsConstructor
public class NoteController {

    private final AgentNoteService noteService;

    @GetMapping
    public ResponseEntity<ApiResponse<List<AgentNote>>> list(
            @RequestParam(required = false) String keyword,
            @AuthenticationPrincipal User user) {
        List<AgentNote> notes = (keyword == null || keyword.isBlank())
                ? noteService.list(user.getId())
                : noteService.search(user.getId(), keyword);
        return ResponseEntity.ok(ApiResponse.success(notes));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<AgentNote>> create(
            @RequestBody CreateNoteRequest request,
            @AuthenticationPrincipal User user) {
        AgentNote note = noteService.create(user.getId(), request.getContent(), request.getTags());
        return ResponseEntity.ok(ApiResponse.success(note));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user) {
        if (!noteService.delete(user.getId(), id)) {
            return ResponseEntity.ok(ApiResponse.notFound("笔记不存在或无权访问"));
        }
        return ResponseEntity.ok(ApiResponse.success());
    }

    @Data
    public static class CreateNoteRequest {
        private String content;
        private String tags;
    }
}
