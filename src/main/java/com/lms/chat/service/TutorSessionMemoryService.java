package com.lms.chat.service;

import com.lms.chat.entity.ChatMessage;
import com.lms.chat.entity.ChatSession;
import com.lms.chat.repository.ChatMessageRepository;
import com.lms.chat.repository.ChatSessionRepository;
import com.lms.common.config.AiWorkerConfig;
import com.lms.common.util.SafeErrors;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestTemplate;

/**
 * Bộ nhớ phiên của Gia sư AI (12/12/2026): mỗi phiên chat có một bản ghi nhớ Markdown ngắn, giống tệp context của các trợ lý lập trình.
 *
 * <p>Trước đây mọi câu hỏi đều gửi kèm 10 tin gần nhất nguyên văn, và tin thứ 11 trở về trước thì AI quên hẳn. Nay khi số tin CHƯA tóm tắt
 * chạm {@link #TRIGGER}, các tin cũ được gộp vào bản ghi nhớ, chỉ giữ {@link #KEEP_RECENT} tin gần nhất ở dạng nguyên văn.
 *
 * <p>Chạy nền SAU khi câu trả lời đã lưu xong nên không làm học viên chờ. Lỗi ở đây chỉ ghi log: phiên vẫn dùng các tin gần nhất như trước
 * và lượt hỏi sau sẽ thử lại.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TutorSessionMemoryService {

    /** Số tin chưa tóm tắt (cả học viên lẫn AI) để bắt đầu tóm tắt: gộp 6 tin một lần, tức khoảng 3 lượt hỏi mới tốn 1 lệnh gọi rẻ. */
    static final int TRIGGER = 10;
    static final int KEEP_RECENT = 4;
    /** Trần số tin đọc mỗi lần — phiên cũ rất dài chỉ tóm tắt phần gần đây. */
    static final int MAX_READ = 40;

    private final ChatSessionRepository chatSessionRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final RestTemplate restTemplate;
    private final AiWorkerConfig aiWorkerConfig;

    /** Một luồng, hàng đợi có trần: việc này không gấp, quá tải thì bỏ qua (lượt hỏi sau tự thử lại). */
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(200),
            r -> {
                Thread t = new Thread(r, "tutor-memory");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.DiscardPolicy());

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /** Gọi trong transaction của lượt hỏi: chỉ xếp việc sau khi tin nhắn đã commit, kẻo luồng nền đọc thiếu tin. */
    public void scheduleAfterCommit(Long sessionId, Long userId, Long courseId) {
        Runnable job = () -> refreshQuietly(sessionId, userId, courseId);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            executor.execute(job);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                executor.execute(job);
            }
        });
    }

    private void refreshQuietly(Long sessionId, Long userId, Long courseId) {
        try {
            refresh(sessionId, userId, courseId);
        } catch (RuntimeException exc) {
            log.warn("Khong cap nhat duoc ghi nho phien chat {}: {}", sessionId, SafeErrors.scrub(exc));
        }
    }

    void refresh(Long sessionId, Long userId, Long courseId) {
        ChatSession session = chatSessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return; // học viên vừa xóa phiên
        }
        long upto = session.getMemoryUptoMessageId() == null ? 0L : session.getMemoryUptoMessageId();
        List<ChatMessage> messages = new ArrayList<>(chatMessageRepository
                .findByChatSession_IdAndIdGreaterThanOrderByIdDesc(sessionId, upto, PageRequest.of(0, MAX_READ)));
        if (messages.size() < TRIGGER) {
            return;
        }
        Collections.reverse(messages);
        List<ChatMessage> old = messages.subList(0, messages.size() - KEEP_RECENT);

        Map<String, Object> payload = Map.of(
                "memory", session.getMemoryMd() == null ? "" : session.getMemoryMd(),
                "messages", old.stream().map(m -> Map.of("sender", m.getSender(), "content", m.getContent())).toList(),
                "user_id", userId,
                "course_id", courseId);
        MemoryRes res = restTemplate.postForObject(aiWorkerConfig.getBaseUrl() + "/api/v1/tutor/memory", payload, MemoryRes.class);
        if (res == null || res.memory() == null || res.memory().isBlank()) {
            return;
        }
        chatSessionRepository.updateMemory(sessionId, res.memory(), old.get(old.size() - 1).getId(), upto);
    }

    /** Khớp response {@code POST /api/v1/tutor/memory} của AI Worker. */
    record MemoryRes(String memory) {}
}
