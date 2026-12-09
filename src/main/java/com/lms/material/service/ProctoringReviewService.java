package com.lms.material.service;

import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.InvalidRequestException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.common.service.NotificationService;
import com.lms.material.entity.ProctoringReviewLog;
import com.lms.material.entity.QuizAttempt;
import com.lms.material.entity.QuizAttemptViolation;
import com.lms.material.repository.ProctoringReviewLogRepository;
import com.lms.material.repository.QuizAttemptRepository;
import com.lms.material.repository.QuizAttemptViolationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * Giám sát thi v2 — giảng viên ghi nhận kết luận sau khi xem video và các cảnh báo.
 *
 * <p>Kết luận của giảng viên (xác nhận vi phạm, hủy kết quả, khôi phục) CHỈ là ghi nhận phía giảng viên kèm thông báo
 * cho học viên (09/12/2026, theo yêu cầu): KHÔNG đổi điểm, trạng thái, số lượt làm bài hay tiến độ học của học viên.
 * Điểm giảng viên muốn ghi nhận (nếu có) được lưu trong nhật ký {@code proctoring_review_logs} (cột {@code score_after})
 * và hiện cho giảng viên, không ghi đè {@code QuizAttempt.score}.
 */
@Service
@RequiredArgsConstructor
public class ProctoringReviewService {

    public static final Set<String> ACTIONS = Set.of("ACCEPT", "FALSE_POSITIVE", "INVALIDATE", "SCORE_OVERRIDE", "RESTORE");
    private static final int MIN_NOTE = 5;
    private static final int MAX_NOTE = 1000;

    private final QuizAttemptRepository quizAttemptRepository;
    private final QuizAttemptViolationRepository violationRepository;
    private final ProctoringReviewLogRepository reviewLogRepository;
    private final NotificationService notificationService;
    private final ProctoringSettings proctoringSettings;

    /** {@code reviewScore} = điểm giảng viên ghi nhận (null nếu không có); {@code score} là điểm thật của học viên, không đổi. */
    public record ReviewResult(String reviewStatus, BigDecimal score, BigDecimal reviewScore, Integer violationCount) {}

    @Transactional
    public ReviewResult review(String instructorEmail, Long attemptId, String action, String note, BigDecimal scoreOverride) {
        QuizAttempt attempt = loadOwned(instructorEmail, attemptId);
        if (action == null || !ACTIONS.contains(action)) {
            throw new InvalidRequestException("Thao tác duyệt không hợp lệ.");
        }
        if (!"COMPLETED".equals(attempt.getStatus())) {
            throw new InvalidRequestException("Chỉ duyệt được lượt thi đã nộp.");
        }
        String cleanNote = note == null ? null : note.strip();
        if (cleanNote != null && cleanNote.length() > MAX_NOTE) {
            throw new InvalidRequestException("Ghi chú tối đa " + MAX_NOTE + " ký tự.");
        }
        boolean needsNote = Set.of("ACCEPT", "INVALIDATE", "SCORE_OVERRIDE", "RESTORE").contains(action);
        if (needsNote && (cleanNote == null || cleanNote.length() < MIN_NOTE)) {
            throw new InvalidRequestException("Vui lòng nhập ghi chú (ít nhất " + MIN_NOTE + " ký tự) để học viên hiểu kết luận này.");
        }
        BigDecimal recorded = null;
        if ("ACCEPT".equals(action) || "SCORE_OVERRIDE".equals(action)) {
            if (scoreOverride != null) {
                if (scoreOverride.signum() < 0 || scoreOverride.compareTo(BigDecimal.TEN) > 0) {
                    throw new InvalidRequestException("Điểm ghi nhận phải nằm trong khoảng từ 0 đến 10.");
                }
                recorded = scoreOverride.setScale(2, RoundingMode.HALF_UP);
            } else if ("SCORE_OVERRIDE".equals(action)) {
                throw new InvalidRequestException("Vui lòng nhập điểm ghi nhận từ 0 đến 10.");
            }
        }

        switch (action) {
            case "ACCEPT", "SCORE_OVERRIDE" -> attempt.setReviewStatus("ACCEPTED");
            case "FALSE_POSITIVE" -> attempt.setReviewStatus("FALSE_POSITIVE");
            case "INVALIDATE" -> {
                if ("INVALIDATED".equals(attempt.getReviewStatus())) {
                    throw new InvalidRequestException("Lượt thi này đã được ghi nhận hủy kết quả trước đó.");
                }
                attempt.setReviewStatus("INVALIDATED");
            }
            case "RESTORE" -> {
                if (attempt.getReviewStatus() == null || "NONE".equals(attempt.getReviewStatus())) {
                    throw new InvalidRequestException("Lượt thi này chưa có kết luận nào nên không có gì để khôi phục.");
                }
                attempt.setReviewStatus("NONE");
            }
            default -> throw new InvalidRequestException("Thao tác duyệt không hợp lệ.");
        }
        attempt.setReviewedBy(reviewerOf(attempt));
        attempt.setReviewedAt(LocalDateTime.now());
        attempt.setReviewNote(cleanNote);
        quizAttemptRepository.save(attempt);

        // Nhật ký: score_before = điểm thật của học viên (không đổi), score_after = điểm giảng viên ghi nhận (nếu có).
        writeLog(attemptId, reviewerOf(attempt), action, cleanNote, attempt.getScore(), recorded);
        notifyStudent(attempt, action, cleanNote);
        return new ReviewResult(attempt.getReviewStatus(), attempt.getScore(), reviewScoreOf(attemptId), attempt.getViolationCount());
    }

    /**
     * Điểm giảng viên đã ghi nhận cho lượt thi: lấy từ nhật ký gần nhất có kết luận. Chỉ ACCEPT/SCORE_OVERRIDE mới mang điểm;
     * các kết luận sau đó (khôi phục, hủy kết quả, không vi phạm) xóa điểm ghi nhận. Dòng nhật ký cũ của SCORE_OVERRIDE (trước
     * khi đổi cách làm) có score_before/score_after là điểm cũ/mới nên vẫn đọc được.
     */
    public BigDecimal reviewScoreOf(Long attemptId) {
        for (ProctoringReviewLog l : reviewLogRepository.findByAttemptIdOrderByCreatedAtDesc(attemptId)) {
            switch (l.getAction()) {
                case "ACCEPT", "SCORE_OVERRIDE" -> {
                    return l.getScoreAfter() != null && (l.getScoreBefore() == null || l.getScoreAfter().compareTo(l.getScoreBefore()) != 0)
                            ? l.getScoreAfter() : null;
                }
                case "FALSE_POSITIVE", "INVALIDATE", "RESTORE" -> {
                    return null;
                }
                default -> { /* DISMISS_VIOLATION... không liên quan tới điểm ghi nhận */ }
            }
        }
        return null;
    }

    /** Đánh dấu (hoặc bỏ đánh dấu) 1 cảnh báo là báo nhầm, rồi tính lại số vi phạm của lượt thi. */
    @Transactional
    public ReviewResult setViolationDismissed(String instructorEmail, Long attemptId, Long violationId, boolean dismissed) {
        QuizAttempt attempt = loadOwned(instructorEmail, attemptId);
        QuizAttemptViolation violation = violationRepository.findById(violationId)
                .filter(v -> v.getAttempt().getId().equals(attemptId))
                .orElseThrow(() -> new ResourceNotFoundException("QuizAttemptViolation", violationId));
        violation.setDismissed(dismissed);
        violationRepository.save(violation);

        List<QuizAttemptViolation> all = violationRepository.findByAttempt_IdOrderByCreatedAtAsc(attemptId);
        int counted = (int) all.stream()
                .filter(v -> !v.isDismissed() && !proctoringSettings.isAdvisory(v.getType()))
                .count();
        attempt.setViolationCount(counted);
        quizAttemptRepository.save(attempt);

        writeLog(attemptId, reviewerOf(attempt), dismissed ? "DISMISS_VIOLATION" : "RESTORE_VIOLATION",
                violation.getType(), attempt.getScore(), attempt.getScore());
        return new ReviewResult(attempt.getReviewStatus(), attempt.getScore(), reviewScoreOf(attemptId), counted);
    }

    private QuizAttempt loadOwned(String instructorEmail, Long attemptId) {
        QuizAttempt attempt = quizAttemptRepository.findByIdForUpdate(attemptId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizAttempt", attemptId));
        String owner = attempt.getQuiz().getMaterialGeneration().getCourse().getInstructor().getEmail();
        if (!owner.equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Chỉ giảng viên sở hữu khóa học mới duyệt được kết quả giám sát thi");
        }
        return attempt;
    }

    /** Người duyệt luôn là chủ khóa học (đã kiểm ở {@link #loadOwned}). */
    private static Long reviewerOf(QuizAttempt attempt) {
        return attempt.getQuiz().getMaterialGeneration().getCourse().getInstructor().getId();
    }

    private void writeLog(Long attemptId, Long reviewerId, String action, String note, BigDecimal before, BigDecimal after) {
        ProctoringReviewLog log = new ProctoringReviewLog();
        log.setAttemptId(attemptId);
        log.setReviewerId(reviewerId);
        log.setAction(action);
        log.setNote(note);
        log.setScoreBefore(before);
        log.setScoreAfter(after);
        reviewLogRepository.save(log);
    }

    /** Thông báo cho học viên: chỉ để thông tin — điểm, số lượt làm bài và tiến độ của bạn không đổi. */
    private void notifyStudent(QuizAttempt attempt, String action, String note) {
        String link = "/exam/" + attempt.getQuiz().getId() + "/history?attemptId=" + attempt.getId();
        String title;
        String content;
        String reason = note == null || note.isBlank() ? "" : " Ghi chú của giảng viên: " + note;
        String unchanged = " Điểm và số lượt làm bài của bạn không thay đổi.";
        switch (action) {
            case "FALSE_POSITIVE" -> {
                title = "Giảng viên đã xem lại bài thi của bạn";
                content = "Giảng viên đã xem lại video và các cảnh báo trong lượt làm bài của bạn, và xác nhận không có hành vi vi phạm." + unchanged + reason;
            }
            case "ACCEPT", "SCORE_OVERRIDE" -> {
                title = "Giảng viên đã ghi nhận vi phạm trong một lượt làm bài";
                content = "Giảng viên đã xem lại video và các cảnh báo trong lượt làm bài của bạn, và ghi nhận có hành vi chưa phù hợp với quy chế thi." + unchanged + reason;
            }
            case "INVALIDATE" -> {
                title = "Giảng viên có ghi chú về một lượt làm bài thi";
                content = "Sau khi xem xét, giảng viên ghi nhận lượt làm bài này là không hợp lệ." + unchanged + reason;
            }
            case "RESTORE" -> {
                title = "Giảng viên đã gỡ kết luận trước đó";
                content = "Giảng viên đã gỡ kết luận đã ghi nhận trước đó cho lượt làm bài này." + unchanged + reason;
            }
            default -> {
                return;
            }
        }
        notificationService.notify(attempt.getUser().getId(), "PROCTORING_REVIEW", title, content, link);
    }
}
