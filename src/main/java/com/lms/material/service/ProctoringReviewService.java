package com.lms.material.service;

import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.InvalidRequestException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.common.service.NotificationService;
import com.lms.enrollment.service.LessonProgressService;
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
 * Giám sát thi v2 — giảng viên đưa ra kết luận sau khi xem video và các cảnh báo.
 *
 * <p>Vì sao cần: tín hiệu AI chỉ mang tính gợi ý (xem {@code ProctoringSettings}); trước đây giảng viên
 * chỉ xem được, không có hành động nào, nên một lần báo nhầm vẫn nằm lại trong hồ sơ học viên. Mọi thao
 * tác đều ghi vào {@code proctoring_review_logs} và gửi thông báo cho học viên.
 *
 * <p>Hủy kết quả KHÔNG đổi {@code status} (vẫn COMPLETED) mà đặt điểm về 0 và {@code reviewStatus=INVALIDATED}:
 * mọi nơi đọc điểm (bảng điểm, tiến độ, phân tích) tự thấy 0 mà không phải sửa từng nơi; riêng việc đếm số
 * lượt thi ở {@code QuizService.startAttempt} bỏ qua lượt đã hủy nên học viên được thi lại.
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
    private final LessonProgressService lessonProgressService;
    private final ProctoringSettings proctoringSettings;

    public record ReviewResult(String reviewStatus, BigDecimal score, BigDecimal originalScore, Integer violationCount) {}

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
        boolean needsNote = Set.of("INVALIDATE", "SCORE_OVERRIDE", "RESTORE").contains(action);
        if (needsNote && (cleanNote == null || cleanNote.length() < MIN_NOTE)) {
            throw new InvalidRequestException("Vui lòng nhập lý do (ít nhất " + MIN_NOTE + " ký tự) để học viên hiểu quyết định này.");
        }

        BigDecimal before = attempt.getScore();
        switch (action) {
            case "ACCEPT" -> attempt.setReviewStatus("ACCEPTED");
            case "FALSE_POSITIVE" -> attempt.setReviewStatus("FALSE_POSITIVE");
            case "INVALIDATE" -> {
                if ("INVALIDATED".equals(attempt.getReviewStatus())) {
                    throw new InvalidRequestException("Lượt thi này đã bị hủy kết quả trước đó.");
                }
                if (attempt.getOriginalScore() == null) {
                    attempt.setOriginalScore(before);
                }
                attempt.setScore(BigDecimal.ZERO);
                attempt.setReviewStatus("INVALIDATED");
            }
            case "SCORE_OVERRIDE" -> {
                if (scoreOverride == null || scoreOverride.signum() < 0 || scoreOverride.compareTo(BigDecimal.TEN) > 0) {
                    throw new InvalidRequestException("Điểm điều chỉnh phải nằm trong khoảng từ 0 đến 10.");
                }
                if (attempt.getOriginalScore() == null) {
                    attempt.setOriginalScore(before);
                }
                attempt.setScore(scoreOverride.setScale(2, RoundingMode.HALF_UP));
            }
            case "RESTORE" -> {
                if (attempt.getOriginalScore() == null) {
                    throw new InvalidRequestException("Lượt thi này chưa bị sửa điểm hay hủy kết quả nên không có gì để khôi phục.");
                }
                attempt.setScore(attempt.getOriginalScore());
                attempt.setOriginalScore(null);
                attempt.setReviewStatus("FALSE_POSITIVE");
            }
            default -> throw new InvalidRequestException("Thao tác duyệt không hợp lệ.");
        }
        attempt.setReviewedBy(reviewerOf(attempt));
        attempt.setReviewedAt(LocalDateTime.now());
        attempt.setReviewNote(cleanNote);
        quizAttemptRepository.save(attempt);

        writeLog(attemptId, reviewerOf(attempt), action, cleanNote, before, attempt.getScore());

        boolean scoreChanged = before == null || attempt.getScore().compareTo(before) != 0;
        if (scoreChanged && Boolean.TRUE.equals(attempt.getQuiz().getIsOfficial())) {
            lessonProgressService.recalculateEnrollmentProgress(
                    attempt.getUser(), attempt.getQuiz().getMaterialGeneration().getCourse());
        }
        notifyStudent(attempt, action, cleanNote, before);
        return new ReviewResult(attempt.getReviewStatus(), attempt.getScore(), attempt.getOriginalScore(), attempt.getViolationCount());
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
        return new ReviewResult(attempt.getReviewStatus(), attempt.getScore(), attempt.getOriginalScore(), counted);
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

    private static String fmt(BigDecimal score) {
        return score == null ? "—" : score.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private void notifyStudent(QuizAttempt attempt, String action, String note, BigDecimal before) {
        String link = "/exam/" + attempt.getQuiz().getId() + "/history";
        String title;
        String content;
        String reason = note == null || note.isBlank() ? "" : " Lý do giảng viên ghi nhận: " + note;
        switch (action) {
            case "FALSE_POSITIVE" -> {
                title = "Giảng viên đã xem lại bài thi của bạn";
                content = "Giảng viên đã xem lại video và các cảnh báo trong lượt làm bài của bạn, và xác nhận không có hành vi vi phạm. Điểm của bạn được giữ nguyên." + reason;
            }
            case "ACCEPT" -> {
                title = "Giảng viên đã xem lại bài thi của bạn";
                content = "Giảng viên đã xem lại video và các cảnh báo trong lượt làm bài của bạn, và ghi nhận có hành vi chưa phù hợp với quy chế thi. Điểm của bạn được giữ nguyên." + reason;
            }
            case "INVALIDATE" -> {
                title = "Kết quả một lượt làm bài thi đã được điều chỉnh";
                content = "Sau khi xem xét, giảng viên quyết định không ghi nhận kết quả của lượt làm bài này. Nếu bài thi vẫn còn mở, bạn có thể làm lại ở một lượt mới." + reason;
            }
            case "SCORE_OVERRIDE" -> {
                title = "Điểm bài thi của bạn đã được điều chỉnh";
                content = "Giảng viên đã điều chỉnh điểm của lượt làm bài này từ " + fmt(before) + " thành " + fmt(attempt.getScore()) + "." + reason;
            }
            case "RESTORE" -> {
                title = "Điểm bài thi của bạn đã được khôi phục";
                content = "Giảng viên đã khôi phục điểm của lượt làm bài này về " + fmt(attempt.getScore()) + "." + reason;
            }
            default -> {
                return;
            }
        }
        notificationService.notify(attempt.getUser().getId(), "PROCTORING_REVIEW", title, content, link);
    }
}
