package com.ai.kb.agent;

import com.ai.kb.agent.dto.AgentChatRequest;
import com.ai.kb.agent.dto.AgentChatResponse;
import com.ai.kb.entity.AgentConversation;
import com.ai.kb.entity.AgentMessage;
import com.ai.kb.repository.AgentConversationRepository;
import com.ai.kb.repository.AgentMessageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AgentServiceTest {

    @Mock
    private AgentConversationRepository conversationRepository;
    @Mock
    private AgentMessageRepository messageRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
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

    /** 可观测的假推理引擎：记录收到的上下文，并写入一条工具步骤与一个来源 */
    private static class RecordingBrain implements AgentBrain {
        private final AgentTrace trace;
        private final boolean available;
        private AgentContext lastContext;
        private int calls;

        RecordingBrain(AgentTrace trace, boolean available) {
            this.trace = trace;
            this.available = available;
        }

        @Override
        public String name() {
            return "stub";
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public AgentAnswer respond(AgentContext context) {
            this.lastContext = context;
            this.calls++;
            trace.addStep("stub_tool", "in=1", "out=2", 3);
            trace.addSources(List.of(new AgentTrace.SourceRef("手册", "片段内容", 0.9)));
            return new AgentAnswer("stub answer: " + context.message(), "stub-model");
        }
    }

    private AgentService serviceWith(AgentBrain... brains) {
        return new AgentService(conversationRepository, messageRepository, List.of(brains), trace, objectMapper);
    }

    private AgentConversation conversation() {
        AgentConversation c = new AgentConversation();
        c.setId(UUID.randomUUID());
        c.setUserId(userId);
        c.setTitle("旧会话");
        c.setMessageCount(0);
        return c;
    }

    @Test
    void chat_newConversation_persistsMessagesAndReturnsTrace() {
        AgentConversation saved = conversation();
        when(conversationRepository.save(any(AgentConversation.class))).thenReturn(saved);
        when(messageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(saved.getId())).thenReturn(List.of());

        AgentChatResponse response = serviceWith(new RecordingBrain(trace, true))
                .chat(userId, new AgentChatRequest(null, "你好"));

        assertEquals(saved.getId(), response.conversationId());
        assertEquals("stub answer: 你好", response.answer());
        assertEquals("stub", response.mode());
        assertEquals("stub-model", response.model());
        assertEquals(1, response.steps().size());
        assertEquals("stub_tool", response.steps().get(0).tool());
        assertEquals(1, response.sources().size());

        verify(messageRepository, times(2)).save(any(AgentMessage.class));
        assertEquals(2, saved.getMessageCount());
    }

    @Test
    void chat_reusesConversationAndPassesHistoryInChronologicalOrder() {
        AgentConversation existing = conversation();
        when(conversationRepository.findByIdAndUserId(existing.getId(), userId)).thenReturn(Optional.of(existing));

        AgentMessage first = new AgentMessage();
        first.setRole("USER");
        first.setContent("q1");
        first.setCreatedAt(LocalDateTime.of(2026, 12, 30, 10, 0));
        AgentMessage second = new AgentMessage();
        second.setRole("ASSISTANT");
        second.setContent("a1");
        second.setCreatedAt(LocalDateTime.of(2026, 12, 30, 10, 1));
        // Repository 按时间倒序返回最近 20 条
        when(messageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(existing.getId()))
                .thenReturn(List.of(second, first));

        RecordingBrain brain = new RecordingBrain(trace, true);
        AgentChatResponse response = serviceWith(brain).chat(userId, new AgentChatRequest(existing.getId(), "q2"));

        assertEquals(existing.getId(), response.conversationId());
        assertEquals(2, brain.lastContext.history().size());
        assertEquals("q1", brain.lastContext.history().get(0).getContent());
        assertEquals("a1", brain.lastContext.history().get(1).getContent());
    }

    @Test
    void chat_blankMessage_throws() {
        AgentService service = serviceWith(new RecordingBrain(trace, true));
        assertThrows(IllegalArgumentException.class, () -> service.chat(userId, new AgentChatRequest(null, "   ")));
        assertThrows(IllegalArgumentException.class, () -> service.chat(userId, null));
        verify(conversationRepository, times(0)).save(any());
    }

    @Test
    void chat_conversationOfAnotherUser_throws() {
        UUID otherId = UUID.randomUUID();
        when(conversationRepository.findByIdAndUserId(otherId, userId)).thenReturn(Optional.empty());

        AgentService service = serviceWith(new RecordingBrain(trace, true));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.chat(userId, new AgentChatRequest(otherId, "hi")));
        assertTrue(e.getMessage().contains("会话不存在"));
    }

    @Test
    void chat_noAvailableBrain_throws() {
        AgentConversation saved = conversation();
        when(conversationRepository.save(any(AgentConversation.class))).thenReturn(saved);
        when(messageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(saved.getId())).thenReturn(List.of());

        AgentService service = serviceWith(new RecordingBrain(trace, false));
        assertThrows(IllegalStateException.class, () -> service.chat(userId, new AgentChatRequest(null, "hi")));
    }

    @Test
    void chat_picksFirstAvailableBrain() {
        AgentConversation saved = conversation();
        when(conversationRepository.save(any(AgentConversation.class))).thenReturn(saved);
        when(messageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(saved.getId())).thenReturn(List.of());

        RecordingBrain unavailable = new RecordingBrain(trace, false);
        RecordingBrain available = new RecordingBrain(trace, true);
        AgentChatResponse response = serviceWith(unavailable, available).chat(userId, new AgentChatRequest(null, "hi"));

        assertEquals(0, unavailable.calls);
        assertEquals(1, available.calls);
        assertEquals("stub", response.mode());
    }

    @Test
    void chat_fallsBackToNextBrainWhenFirstThrows() {
        AgentConversation saved = conversation();
        when(conversationRepository.save(any(AgentConversation.class))).thenReturn(saved);
        when(messageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(saved.getId())).thenReturn(List.of());

        RecordingBrain failing = new RecordingBrain(trace, true) {
            @Override
            public AgentAnswer respond(AgentContext context) {
                throw new RuntimeException("model unavailable");
            }
        };
        RecordingBrain backup = new RecordingBrain(trace, true);

        AgentChatResponse response = serviceWith(failing, backup).chat(userId, new AgentChatRequest(null, "hi"));

        assertEquals("stub", response.mode());
        assertEquals(1, backup.calls);
        assertEquals("stub answer: hi", response.answer());
    }

    @Test
    void listConversations_delegatesToRepository() {
        when(conversationRepository.findByUserIdOrderByUpdatedAtDesc(userId)).thenReturn(List.of(conversation()));
        assertEquals(1, serviceWith(new RecordingBrain(trace, true)).listConversations(userId).size());
    }

    @Test
    void listMessages_notOwned_throws() {
        UUID id = UUID.randomUUID();
        when(conversationRepository.findByIdAndUserId(id, userId)).thenReturn(Optional.empty());
        assertThrows(IllegalArgumentException.class,
                () -> serviceWith(new RecordingBrain(trace, true)).listMessages(userId, id));
    }

    @Test
    void listMessages_returnsMessages() {
        AgentConversation existing = conversation();
        when(conversationRepository.findByIdAndUserId(existing.getId(), userId)).thenReturn(Optional.of(existing));
        AgentMessage m = new AgentMessage();
        m.setRole("USER");
        m.setContent("hi");
        when(messageRepository.findByConversationIdOrderByCreatedAtAsc(existing.getId())).thenReturn(List.of(m));

        List<AgentMessage> messages = serviceWith(new RecordingBrain(trace, true)).listMessages(userId, existing.getId());
        assertEquals(1, messages.size());
        assertEquals("hi", messages.get(0).getContent());
    }

    @Test
    void deleteConversation_removesMessagesThenConversation() {
        AgentConversation existing = conversation();
        when(conversationRepository.findByIdAndUserId(existing.getId(), userId)).thenReturn(Optional.of(existing));

        serviceWith(new RecordingBrain(trace, true)).deleteConversation(userId, existing.getId());

        verify(messageRepository).deleteByConversationId(existing.getId());
        verify(conversationRepository).delete(existing);
    }

    @Test
    void chat_persistsToolStepsAndSourcesAsJson() {
        AgentConversation saved = conversation();
        when(conversationRepository.save(any(AgentConversation.class))).thenReturn(saved);
        when(messageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(saved.getId())).thenReturn(List.of());

        serviceWith(new RecordingBrain(trace, true)).chat(userId, new AgentChatRequest(null, "hi"));

        ArgumentCaptor<AgentMessage> captor = ArgumentCaptor.forClass(AgentMessage.class);
        verify(messageRepository, times(2)).save(captor.capture());
        AgentMessage assistant = captor.getAllValues().get(1);
        assertEquals("ASSISTANT", assistant.getRole());
        assertTrue(assistant.getToolSteps().contains("stub_tool"), assistant.getToolSteps());
        assertTrue(assistant.getSources().contains("片段内容"), assistant.getSources());
    }
}
