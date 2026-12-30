package com.ai.kb.service;

import com.ai.kb.entity.AgentNote;
import com.ai.kb.repository.AgentNoteRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AgentNoteServiceTest {

    @Mock
    private AgentNoteRepository noteRepository;

    private AgentNoteService service;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new AgentNoteService(noteRepository);
    }

    @Test
    void create_trimsContentAndTags() {
        when(noteRepository.save(any(AgentNote.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AgentNote note = service.create(userId, "  买牛奶  ", "  生活 ");

        assertEquals("买牛奶", note.getContent());
        assertEquals("生活", note.getTags());
        assertEquals(userId, note.getUserId());
    }

    @Test
    void create_blankTagsBecomesNull() {
        when(noteRepository.save(any(AgentNote.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertNull(service.create(userId, "内容", "   ").getTags());
    }

    @Test
    void create_blankContent_throws() {
        assertThrows(IllegalArgumentException.class, () -> service.create(userId, "  ", null));
        verify(noteRepository, never()).save(any());
    }

    @Test
    void search_blankKeyword_listsAllNotes() {
        when(noteRepository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of(new AgentNote()));

        assertEquals(1, service.search(userId, "  ").size());
        verify(noteRepository, never()).findByUserIdAndContentContainingIgnoreCaseOrderByCreatedAtDesc(any(), anyString());
    }

    @Test
    void search_withKeyword_usesRepositoryQuery() {
        when(noteRepository.findByUserIdAndContentContainingIgnoreCaseOrderByCreatedAtDesc(userId, "牛奶"))
                .thenReturn(List.of(new AgentNote()));

        assertEquals(1, service.search(userId, " 牛奶 ").size());
        verify(noteRepository).findByUserIdAndContentContainingIgnoreCaseOrderByCreatedAtDesc(userId, "牛奶");
    }

    @Test
    void delete_notFound_returnsFalse() {
        UUID id = UUID.randomUUID();
        when(noteRepository.findByIdAndUserId(id, userId)).thenReturn(Optional.empty());

        assertFalse(service.delete(userId, id));
        verify(noteRepository, never()).delete(any());
    }

    @Test
    void delete_found_deletesAndReturnsTrue() {
        UUID id = UUID.randomUUID();
        AgentNote note = new AgentNote();
        note.setId(id);
        when(noteRepository.findByIdAndUserId(id, userId)).thenReturn(Optional.of(note));

        assertTrue(service.delete(userId, id));
        verify(noteRepository).delete(eq(note));
    }
}
