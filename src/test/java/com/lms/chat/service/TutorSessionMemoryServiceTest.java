package com.lms.chat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lms.chat.entity.ChatMessage;
import com.lms.chat.entity.ChatSession;
import com.lms.chat.repository.ChatMessageRepository;
import com.lms.chat.repository.ChatSessionRepository;
import com.lms.common.config.AiWorkerConfig;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.RestTemplate;

@ExtendWith(MockitoExtension.class)
class TutorSessionMemoryServiceTest {

    @Mock private ChatSessionRepository chatSessionRepository;
    @Mock private ChatMessageRepository chatMessageRepository;
    @Mock private RestTemplate restTemplate;
    @Mock private AiWorkerConfig aiWorkerConfig;
    @InjectMocks private TutorSessionMemoryService service;

    private final ChatSession session = new ChatSession();

    @BeforeEach
    void setUp() {
        session.setId(5L);
        when(chatSessionRepository.findById(5L)).thenReturn(Optional.of(session));
    }

    /** Tin có id từ {@code from} đến {@code to}, mới nhất trước — đúng thứ tự repository trả về. */
    private static List<ChatMessage> messagesDesc(long from, long to) {
        return LongStream.rangeClosed(from, to).map(i -> to + from - i).mapToObj(id -> {
            ChatMessage m = new ChatMessage();
            m.setId(id);
            m.setSender(id % 2 == 1 ? "USER" : "AI");
            m.setContent("tin " + id);
            return m;
        }).toList();
    }

    @Test
    void refresh_belowTrigger_doesNotCallAi() {
        when(chatMessageRepository.findByChatSession_IdAndIdGreaterThanOrderByIdDesc(eq(5L), eq(0L), any()))
                .thenReturn(messagesDesc(1, 8));
        service.refresh(5L, 1L, 9L);
        verifyNoInteractions(restTemplate);
        verify(chatSessionRepository, never()).updateMemory(anyLong(), any(), anyLong(), anyLong());
    }

    @SuppressWarnings("unchecked")
    @Test
    void refresh_summarizesAllButTheLastFour_andMovesTheMarker() {
        session.setMemoryMd("cu");
        session.setMemoryUptoMessageId(10L);
        when(chatMessageRepository.findByChatSession_IdAndIdGreaterThanOrderByIdDesc(eq(5L), eq(10L), any()))
                .thenReturn(messagesDesc(11, 20));
        when(restTemplate.postForObject(contains("/tutor/memory"), any(), any()))
                .thenReturn(new TutorSessionMemoryService.MemoryRes("moi"));

        service.refresh(5L, 1L, 9L);

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(restTemplate).postForObject(contains("/tutor/memory"), payload.capture(), any());
        Map<String, Object> body = (Map<String, Object>) payload.getValue();
        assertThat(body).containsEntry("memory", "cu");
        assertThat((List<Map<String, String>>) body.get("messages")).extracting(m -> m.get("content"))
                .containsExactly("tin 11", "tin 12", "tin 13", "tin 14", "tin 15", "tin 16");
        verify(chatSessionRepository).updateMemory(5L, "moi", 16L, 10L);
    }

    @Test
    void refresh_blankAiResult_keepsTheOldMemory() {
        when(chatMessageRepository.findByChatSession_IdAndIdGreaterThanOrderByIdDesc(eq(5L), eq(0L), any()))
                .thenReturn(messagesDesc(1, 10));
        when(restTemplate.postForObject(contains("/tutor/memory"), any(), any()))
                .thenReturn(new TutorSessionMemoryService.MemoryRes(" "));
        service.refresh(5L, 1L, 9L);
        verify(chatSessionRepository, never()).updateMemory(anyLong(), any(), anyLong(), anyLong());
    }
}
