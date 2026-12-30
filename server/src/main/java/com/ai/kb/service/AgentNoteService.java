package com.ai.kb.service;

import com.ai.kb.entity.AgentNote;
import com.ai.kb.repository.AgentNoteRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 个人笔记服务
 *
 * 所有方法都按 userId 隔离：用户只能读写自己的笔记。
 * 既供 REST 接口（/api/notes）使用，也供 Agent 工具（NoteTools）使用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentNoteService {

    private final AgentNoteRepository noteRepository;

    @Transactional
    public AgentNote create(UUID userId, String content, String tags) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("笔记内容不能为空");
        }
        AgentNote note = new AgentNote();
        note.setUserId(userId);
        note.setContent(content.strip());
        note.setTags(tags == null || tags.isBlank() ? null : tags.strip());
        AgentNote saved = noteRepository.save(note);
        log.info("[Note] 创建笔记 user:{} id:{}", userId, saved.getId());
        return saved;
    }

    public List<AgentNote> list(UUID userId) {
        return noteRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    public List<AgentNote> search(UUID userId, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return list(userId);
        }
        return noteRepository.findByUserIdAndContentContainingIgnoreCaseOrderByCreatedAtDesc(userId, keyword.strip());
    }

    public Optional<AgentNote> find(UUID userId, UUID noteId) {
        return noteRepository.findByIdAndUserId(noteId, userId);
    }

    /** 删除成功返回 true；笔记不存在或不属于该用户返回 false */
    @Transactional
    public boolean delete(UUID userId, UUID noteId) {
        Optional<AgentNote> note = noteRepository.findByIdAndUserId(noteId, userId);
        if (note.isEmpty()) {
            return false;
        }
        noteRepository.delete(note.get());
        log.info("[Note] 删除笔记 user:{} id:{}", userId, noteId);
        return true;
    }
}
