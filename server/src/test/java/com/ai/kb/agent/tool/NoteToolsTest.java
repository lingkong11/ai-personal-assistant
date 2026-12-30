package com.ai.kb.agent.tool;

import com.ai.kb.agent.AgentTrace;
import com.ai.kb.entity.AgentNote;
import com.ai.kb.service.AgentNoteService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NoteToolsTest {

    @Mock
    private AgentNoteService noteService;

    private AgentTrace trace;
    private final UUID userId = UUID.randomUUID();
    private NoteTools tools;

    @BeforeEach
    void setUp() {
        trace = new AgentTrace();
        trace.clear();
        tools = new NoteTools(userId, noteService, trace);
    }

    @AfterEach
    void tearDown() {
        trace.clear();
    }

    private AgentNote note(String content, String tags) {
        AgentNote n = new AgentNote();
        n.setId(UUID.randomUUID());
        n.setUserId(userId);
        n.setContent(content);
        n.setTags(tags);
        n.setCreatedAt(LocalDateTime.of(2026, 12, 30, 10, 0));
        return n;
    }

    @Test
    void saveNote_returnsSavedId() {
        AgentNote saved = note("明天 10 点开会", "工作");
        when(noteService.create(userId, "明天 10 点开会", "工作")).thenReturn(saved);

        String out = tools.saveNote("明天 10 点开会", "工作");

        assertTrue(out.contains("已保存笔记") && out.contains(saved.getId().toString()), out);
        assertEquals("save_note", trace.steps().get(0).tool());
    }

    @Test
    void saveNote_blankContent_returnsError() {
        when(noteService.create(eq(userId), any(), any())).thenThrow(new IllegalArgumentException("笔记内容不能为空"));
        assertTrue(tools.saveNote("", null).contains("保存失败"));
    }

    @Test
    void listNotes_empty() {
        when(noteService.list(userId)).thenReturn(List.of());
        assertEquals("还没有任何笔记。", tools.listNotes());
    }

    @Test
    void listNotes_formatsNotes() {
        when(noteService.list(userId)).thenReturn(List.of(note("买牛奶", "生活")));
        String out = tools.listNotes();
        assertTrue(out.contains("买牛奶") && out.contains("#生活"), out);
    }

    @Test
    void searchNotes_passesKeyword() {
        when(noteService.search(userId, "牛奶")).thenReturn(List.of(note("买牛奶", null)));
        assertTrue(tools.searchNotes("牛奶").contains("买牛奶"));
        verify(noteService).search(userId, "牛奶");
    }

    @Test
    void deleteNote_invalidUuid() {
        assertTrue(tools.deleteNote("not-a-uuid").contains("格式不正确"));
        verify(noteService, never()).delete(any(), any());
    }

    @Test
    void deleteNote_notFound() {
        UUID id = UUID.randomUUID();
        when(noteService.delete(userId, id)).thenReturn(false);
        assertTrue(tools.deleteNote(id.toString()).contains("未找到该笔记"));
    }

    @Test
    void deleteNote_success() {
        UUID id = UUID.randomUUID();
        when(noteService.delete(userId, id)).thenReturn(true);
        assertTrue(tools.deleteNote(id.toString()).contains("已删除笔记"));
    }
}
