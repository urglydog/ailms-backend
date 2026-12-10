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
import java.util.Locale;
import java.util.Set;

/**
 * Giám sát thi v2 — giảng viên ghi nhận kết luận sau khi xem video và các cảnh báo.
 *
 * <p>Tác dụng của kết luận lên điểm của học viên (10/12/2026, theo yêu cầu; áp dụng cho MỌI bài thi):
 * <ul>
 *   <li>Xác nhận vi phạm có nhập điểm: điểm đó thành điểm của lượt thi.</li>
 *   <li>Hủy kết quả: lượt thi được tính 0 điểm. Khôi phục: trả lại điểm máy chấm.</li>
 * </ul>
 * Bài cho làm nhiều lần lấy điểm cao nhất nên điểm chung tự tính lại theo điểm mới. Điểm máy chấm được giữ ở
 * {@code QuizAttempt.originalScore}. Số lượt làm bài không bao giờ đổi; XP và chứng chỉ đã cấp không bị thu hồi.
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
    private final LessonProgressService lessonProgressService;

    /** {@code score} = điểm hiện tại của lượt thi sau thao tác. */
    public record ReviewResult(String reviewStatus, BigDecimal score, Integer violationCount) {}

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
                    throw new InvalidRequestException("Điểm phải nằm trong khoảng từ 0 đến 10.");
                }
                recorded = scoreOverride.setScale(2, RoundingMode.HALF_UP);
            } else if ("SCORE_OVERRIDE".equals(action)) {
                throw new InvalidRequestException("Vui lòng nhập điểm từ 0 đến 10.");
            }
        }

        boolean wasInvalidated = "INVALIDATED".equals(attempt.getReviewStatus());
        BigDecimal before = attempt.getScore();

        switch (action) {
            case "ACCEPT", "SCORE_OVERRIDE" -> attempt.setReviewStatus("ACCEPTED");
            case "FALSE_POSITIVE" -> attempt.setReviewStatus("FALSE_POSITIVE");
            case "INVALIDATE" -> {
                if (wasInvalidated) {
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
        applyToScore(attempt, action, recorded, wasInvalidated);
        boolean scoreChanged = before.compareTo(attempt.getScore()) != 0;
        attempt.setReviewedBy(reviewerOf(attempt));
        attempt.setReviewedAt(LocalDateTime.now());
        attempt.setReviewNote(cleanNote);
        quizAttemptRepository.save(attempt);

        writeLog(attemptId, reviewerOf(attempt), action, cleanNote, before, attempt.getScore());
        if (scoreChanged) {
            // Điểm đổi có thể làm đổi trạng thái "đạt" của bài thi chính thức -> tính lại tiến độ khóa học.
            lessonProgressService.recalculateEnrollmentProgress(attempt.getUser(),
                    attempt.getQuiz().getMaterialGeneration().getCourse());
        }
        notifyStudent(attempt, action, cleanNote, before);
        return new ReviewResult(attempt.getReviewStatus(), attempt.getScore(), attempt.getViolationCount());
    }

    private static void applyToScore(QuizAttempt attempt, String action, BigDecimal newScore, boolean wasInvalidated) {
        switch (action) {
            case "INVALIDATE" -> overrideScore(attempt, BigDecimal.ZERO.setScale(2));
            case "RESTORE", "FALSE_POSITIVE" -> restoreMachineScore(attempt);
            case "ACCEPT", "SCORE_OVERRIDE" -> {
                if (newScore != null) {
                    overrideScore(attempt, newScore);
                    // Nhập lại đúng điểm máy chấm = không còn điều chỉnh gì.
                    if (attempt.getOriginalScore().compareTo(newScore) == 0) {
                        attempt.setOriginalScore(null);
                    }
                } else if (wasInvalidated) {
                    restoreMachineScore(attempt);
                }
            }
            default -> { /* đã chặn ở trên */ }
        }
    }

    /** Không ghi đè originalScore đã có: sửa nhiều lần thì khôi phục vẫn về đúng điểm máy chấm ban đầu. */
    private static void overrideScore(QuizAttempt attempt, BigDecimal newScore) {
        if (attempt.getOriginalScore() == null) {
            attempt.setOriginalScore(attempt.getScore());
        }
        attempt.setScore(newScore);
    }

    private static void restoreMachineScore(QuizAttempt attempt) {
        if (attempt.getOriginalScore() != null) {
            attempt.setScore(attempt.getOriginalScore());
            attempt.setOriginalScore(null);
        }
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
        return new ReviewResult(attempt.getReviewStatus(), attempt.getScore(), counted);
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

    /** Thông báo cho học viên: chuyện gì đã xảy ra, điểm có đổi không (từ bao nhiêu thành bao nhiêu) và ghi chú. */
    private void notifyStudent(QuizAttempt attempt, String action, String note, BigDecimal before) {
        boolean manyAttempts = !Integer.valueOf(1).equals(attempt.getQuiz().getMaxAttempts());
        String link = "/exam/" + attempt.getQuiz().getId() + "/history?attemptId=" + attempt.getId();
        boolean changed = before.compareTo(attempt.getScore()) != 0;
        String effect = changed
                ? " Điểm của lượt làm bài này được điều chỉnh từ " + formatScore(before) + " thành "
                        + formatScore(attempt.getScore()) + " (thang điểm 10)."
                        + (manyAttempts ? " Điểm cao nhất của bạn được tính lại theo điểm mới này." : "")
                : " Điểm và số lượt làm bài của bạn không thay đổi.";
        String reason = note == null || note.isBlank() ? "" : " Ghi chú của giảng viên: " + note;
        String title;
        String content;
        switch (action) {
            case "FALSE_POSITIVE" -> {
                title = "Giảng viên đã xem lại bài thi của bạn";
                content = "Giảng viên đã xem lại video và các cảnh báo trong lượt làm bài của bạn, và xác nhận không có hành vi vi phạm." + effect + reason;
            }
            case "ACCEPT", "SCORE_OVERRIDE" -> {
                title = changed ? "Giảng viên đã điều chỉnh điểm bài thi của bạn" : "Giảng viên đã ghi nhận vi phạm trong một lượt làm bài";
                content = "Giảng viên đã xem lại video và các cảnh báo trong lượt làm bài của bạn, và ghi nhận có hành vi chưa phù hợp với quy chế thi." + effect + reason;
            }
            case "INVALIDATE" -> {
                title = "Kết quả một lượt làm bài của bạn đã bị hủy";
                content = "Sau khi xem lại video và các cảnh báo, giảng viên đã hủy kết quả lượt làm bài này nên lượt này được tính 0 điểm."
                        + " Số lượt làm bài của bạn không thay đổi."
                        + (manyAttempts ? " Điểm cao nhất của bạn được tính từ các lượt làm bài còn lại." : "")
                        + reason;
            }
            case "RESTORE" -> {
                title = "Giảng viên đã gỡ kết luận trước đó";
                content = "Giảng viên đã gỡ kết luận đã ghi nhận trước đó cho lượt làm bài này." + effect + reason;
            }
            default -> {
                return;
            }
        }
        notificationService.notify(attempt.getUser().getId(), "PROCTORING_REVIEW", title, content, link);
    }

    private static String formatScore(BigDecimal score) {
        return String.format(Locale.forLanguageTag("vi-VN"), "%.2f", score);
    }
}
