package com.ai.kb.agent.tool;

import com.ai.kb.agent.AgentTrace;
import com.ai.kb.entity.KnowledgeBase;
import com.ai.kb.service.EmbeddingService;
import com.ai.kb.service.KnowledgeBaseService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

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

@ExtendWith(MockitoExtension.class)
class KnowledgeToolsTest {

    @Mock
    private KnowledgeBaseService knowledgeBaseService;
    @Mock
    private EmbeddingService embeddingService;

    private AgentTrace trace;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        trace = new AgentTrace();
        trace.clear();
    }

    @AfterEach
    void tearDown() {
        trace.clear();
    }

    private KnowledgeBase kb(String name) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(UUID.randomUUID());
        kb.setName(name);
        kb.setDescription(name + " 描述");
        return kb;
    }

    @Test
    void searchKnowledgeBase_mergesAcrossKbsAndSortsByScore() {
        KnowledgeBase alpha = kb("Alpha");
        KnowledgeBase beta = kb("Beta");
        when(knowledgeBaseService.findAccessible(userId)).thenReturn(List.of(alpha, beta));
        when(embeddingService.search(alpha.getId(), "q", 5)).thenReturn(List.of(
                Map.of("content", "A-低分片段", "score", 0.4),
                Map.of("content", "A-高分片段", "score", 0.9)));
        when(embeddingService.search(beta.getId(), "q", 5)).thenReturn(List.of(
                Map.of("content", "B-中分片段", "score", 0.7)));

        KnowledgeTools tools = new KnowledgeTools(userId, knowledgeBaseService, embeddingService, trace, 5);
        String out = tools.searchKnowledgeBase("q", null);

        assertTrue(out.indexOf("A-高分片段") < out.indexOf("B-中分片段"), out);
        assertTrue(out.indexOf("B-中分片段") < out.indexOf("A-低分片段"), out);
        assertEquals(3, trace.sources().size());
        assertEquals("search_knowledge_base", trace.steps().get(0).tool());
    }

    @Test
    void searchKnowledgeBase_filtersByKbName() {
        KnowledgeBase alpha = kb("Alpha");
        KnowledgeBase beta = kb("Beta");
        when(knowledgeBaseService.findAccessible(userId)).thenReturn(List.of(alpha, beta));
        when(embeddingService.search(beta.getId(), "q", 5)).thenReturn(List.of(
                Map.of("content", "Beta 命中", "score", 0.8)));

        KnowledgeTools tools = new KnowledgeTools(userId, knowledgeBaseService, embeddingService, trace, 5);
        String out = tools.searchKnowledgeBase("q", "bet");

        assertTrue(out.contains("Beta 命中"));
        verify(embeddingService, never()).search(eq(alpha.getId()), anyString(), anyInt());
    }

    @Test
    void searchKnowledgeBase_noAccessibleKb() {
        when(knowledgeBaseService.findAccessible(userId)).thenReturn(List.of());
        KnowledgeTools tools = new KnowledgeTools(userId, knowledgeBaseService, embeddingService, trace, 5);

        String out = tools.searchKnowledgeBase("q", null);

        assertTrue(out.contains("没有找到匹配的知识库"));
        assertEquals(0, trace.sources().size());
    }

    @Test
    void searchKnowledgeBase_noHits() {
        KnowledgeBase alpha = kb("Alpha");
        when(knowledgeBaseService.findAccessible(userId)).thenReturn(List.of(alpha));
        when(embeddingService.search(alpha.getId(), "q", 5)).thenReturn(List.of());
        KnowledgeTools tools = new KnowledgeTools(userId, knowledgeBaseService, embeddingService, trace, 5);

        assertTrue(tools.searchKnowledgeBase("q", null).contains("没有检索到相关内容"));
    }

    @Test
    void searchKnowledgeBase_blankQuery() {
        KnowledgeTools tools = new KnowledgeTools(userId, knowledgeBaseService, embeddingService, trace, 5);
        assertTrue(tools.searchKnowledgeBase("  ", null).contains("不能为空"));
    }

    @Test
    void listKnowledgeBases_listsNames() {
        when(knowledgeBaseService.findAccessible(userId)).thenReturn(List.of(kb("Alpha"), kb("Beta")));
        KnowledgeTools tools = new KnowledgeTools(userId, knowledgeBaseService, embeddingService, trace, 5);

        String out = tools.listKnowledgeBases();

        assertTrue(out.contains("Alpha") && out.contains("Beta"), out);
        assertEquals("list_knowledge_bases", trace.steps().get(0).tool());
    }

    @Test
    void listKnowledgeBases_empty() {
        when(knowledgeBaseService.findAccessible(userId)).thenReturn(List.of());
        KnowledgeTools tools = new KnowledgeTools(userId, knowledgeBaseService, embeddingService, trace, 5);
        assertTrue(tools.listKnowledgeBases().contains("还没有可访问的知识库"));
    }
}
