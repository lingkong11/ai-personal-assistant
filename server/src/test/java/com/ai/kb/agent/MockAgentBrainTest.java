package com.ai.kb.agent;

import com.ai.kb.entity.AgentNote;
import com.ai.kb.entity.KnowledgeBase;
import com.ai.kb.service.AgentNoteService;
import com.ai.kb.service.EmbeddingService;
import com.ai.kb.service.KnowledgeBaseService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MockAgentBrain：无 API Key 时的本地规则引擎。
 * 验证意图识别 → 调用工具 → 记录轨迹这条链路。
 */
@ExtendWith(MockitoExtension.class)
class MockAgentBrainTest {

    @Mock
    private KnowledgeBaseService knowledgeBaseService;
    @Mock
    private EmbeddingService embeddingService;
    @Mock
    private AgentNoteService noteService;

    private AgentTrace trace;
    private MockAgentBrain brain;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        trace = new AgentTrace();
        trace.clear();
        brain = new MockAgentBrain(knowledgeBaseService, embeddingService, noteService, trace, 5);
    }

    @AfterEach
    void tearDown() {
        trace.clear();
    }

    private AgentContext context(String message) {
        return new AgentContext(userId, UUID.randomUUID(), message, List.of());
    }

    @Test
    void name_andAvailability() {
        assertEquals("mock", brain.name());
        assertTrue(brain.available());
    }

    @Test
    void timeIntent_callsCurrentTime() {
        AgentBrain.AgentAnswer answer = brain.respond(context("现在几点了"));
        assertTrue(answer.answer().contains("【当前时间】"), answer.answer());
        assertEquals("mock", answer.model());
        assertEquals("current_time", trace.steps().get(0).tool());
    }

    @Test
    void calculateIntent_callsCalculator() {
        AgentBrain.AgentAnswer answer = brain.respond(context("帮我计算 (120+30)*0.8"));
        assertTrue(answer.answer().contains("【计算结果】"), answer.answer());
        assertTrue(answer.answer().contains("120"), answer.answer());
        assertEquals("calculate", trace.steps().get(0).tool());
    }

    @Test
    void saveNoteIntent_stripsPrefixAndSaves() {
        AgentNote saved = new AgentNote();
        saved.setId(UUID.randomUUID());
        saved.setContent("明天 10 点开会");
        when(noteService.create(userId, "明天 10 点开会", null)).thenReturn(saved);

        AgentBrain.AgentAnswer answer = brain.respond(context("记一下：明天 10 点开会"));

        assertTrue(answer.answer().contains("【保存笔记】"), answer.answer());
        verify(noteService).create(userId, "明天 10 点开会", null);
    }

    @Test
    void listNotesIntent_listsNotes() {
        AgentNote note = new AgentNote();
        note.setId(UUID.randomUUID());
        note.setContent("买牛奶");
        note.setCreatedAt(LocalDateTime.of(2026, 12, 30, 9, 0));
        when(noteService.list(userId)).thenReturn(List.of(note));

        AgentBrain.AgentAnswer answer = brain.respond(context("列出我的笔记"));

        assertTrue(answer.answer().contains("【我的笔记】") && answer.answer().contains("买牛奶"), answer.answer());
    }

    @Test
    void knowledgeIntent_searchesAccessibleKbs() {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(UUID.randomUUID());
        kb.setName("技术笔记");
        when(knowledgeBaseService.findAccessible(userId)).thenReturn(List.of(kb));
        when(embeddingService.search(eq(kb.getId()), anyString(), eq(5)))
                .thenReturn(List.of(Map.of("content", "Tika 用于文档解析", "score", 0.88)));

        AgentBrain.AgentAnswer answer = brain.respond(context("知识库里有没有关于文档解析的文档"));

        assertTrue(answer.answer().contains("【知识库检索】"), answer.answer());
        assertTrue(answer.answer().contains("Tika 用于文档解析"), answer.answer());
        assertEquals(1, trace.sources().size());
        assertEquals("技术笔记", trace.sources().get(0).title());
    }

    @Test
    void noIntent_fallsBackToKnowledgeSearchThenHelp() {
        when(knowledgeBaseService.findAccessible(userId)).thenReturn(List.of());

        AgentBrain.AgentAnswer answer = brain.respond(context("你好"));

        assertTrue(answer.answer().contains("我可以帮你做这些事"), answer.answer());
    }

    @Test
    void answerAlwaysCarriesMockDisclaimer() {
        AgentBrain.AgentAnswer answer = brain.respond(context("现在几点"));
        assertTrue(answer.answer().startsWith("（本地 Mock 模式"));
    }

    @Test
    void deleteNoteIntent_requiresUuid() {
        AgentBrain.AgentAnswer answer = brain.respond(context("删除笔记"));
        assertTrue(answer.answer().contains("请提供要删除的笔记 ID"), answer.answer());
    }

    @Test
    void kbListIntent_listsKnowledgeBases() {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(UUID.randomUUID());
        kb.setName("技术笔记");
        when(knowledgeBaseService.findAccessible(userId)).thenReturn(List.of(kb));

        AgentBrain.AgentAnswer answer = brain.respond(context("我有哪些知识库"));

        assertTrue(answer.answer().contains("【知识库列表】") && answer.answer().contains("技术笔记"), answer.answer());
        verify(embeddingService, never()).search(eq(kb.getId()), anyString(), anyInt());
        assertTrue(trace.sources().isEmpty());
    }
}
