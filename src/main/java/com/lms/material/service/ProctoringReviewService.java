package com.lms.material.service;

import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.InvalidRequestException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.common.service.NotificationService;
import com.lms.enrollment.service.LessonProgressService;
import com.lms.material.entity.ProctoringReviewLog;
import com.lms.material.entity.Quiz;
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
 * <p>Tác dụng của kết luận lên điểm của học viên (10/12/2026, theo yêu cầu):
 * <ul>
 *   <li>Bài thi một lần ({@code maxAttempts = 1}): điểm giảng viên nhập khi xác nhận vi phạm trở thành điểm chính thức.</li>
 *   <li>Bài cho làm nhiều lần: điểm nhập kèm chỉ để ghi nhận (nhật ký {@code proctoring_review_logs.score_after}).</li>
 *   <li>Cả hai loại: hủy kết quả đưa lượt đó về 0 điểm (nên tự rơi khỏi điểm cao nhất), khôi phục trả lại điểm máy chấm.</li>
 * </ul>
 * Điểm máy chấm được giữ ở {@code QuizAttempt.originalScore}. Số lượt làm bài không bao giờ đổi; XP và chứng chỉ đã cấp
 * không bị thu hồi.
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

    /** {@code score} = điểm chính thức của lượt thi; {@code reviewScore} = điểm chỉ ghi nhận ở bài nhiều lần (null nếu không có). */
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
                    throw new InvalidRequestException("Điểm phải nằm trong khoảng từ 0 đến 10.");
                }
                recorded = scoreOverride.setScale(2, RoundingMode.HALF_UP);
            } else if ("SCORE_OVERRIDE".equals(action)) {
                throw new InvalidRequestException("Vui lòng nhập điểm từ 0 đến 10.");
            }
        }

        boolean singleAttempt = isSingleAttempt(attempt.getQuiz());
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
        applyToScore(attempt, action, recorded, singleAttempt, wasInvalidated);
        boolean scoreChanged = before.compareTo(attempt.getScore()) != 0;
        attempt.setReviewedBy(reviewerOf(attempt));
        attempt.setReviewedAt(LocalDateTime.now());
        attempt.setReviewNote(cleanNote);
        quizAttemptRepository.save(attempt);

        // Nhật ký: thường là điểm trước -> điểm sau. Riêng điểm "chỉ ghi nhận" (bài nhiều lần) thì
        // score_before = điểm của học viên, score_after = điểm giảng viên ghi nhận.
        boolean recordOnly = !singleAttempt && ("ACCEPT".equals(action) || "SCORE_OVERRIDE".equals(action));
        writeLog(attemptId, reviewerOf(attempt), action, cleanNote,
                recordOnly ? attempt.getScore() : before, recordOnly ? recorded : attempt.getScore());
        if (scoreChanged) {
            // Điểm đổi có thể làm đổi trạng thái "đạt" của bài thi chính thức -> tính lại tiến độ khóa học.
            lessonProgressService.recalculateEnrollmentProgress(attempt.getUser(),
                    attempt.getQuiz().getMaterialGeneration().getCourse());
        }
        notifyStudent(attempt, action, cleanNote, before, singleAttempt);
        return new ReviewResult(attempt.getReviewStatus(), attempt.getScore(), recordedScoreOf(attempt), attempt.getViolationCount());
    }

    public static boolean isSingleAttempt(Quiz quiz) {
        return Integer.valueOf(1).equals(quiz.getMaxAttempts());
    }

    /** Điểm "chỉ ghi nhận" để hiện cho giảng viên; bài một lần thì điểm đã là điểm chính thức nên trả null. */
    public BigDecimal recordedScoreOf(QuizAttempt attempt) {
        return isSingleAttempt(attempt.getQuiz()) ? null : reviewScoreOf(attempt.getId());
    }

    private static void applyToScore(QuizAttempt attempt, String action, BigDecimal newScore,
                                     boolean singleAttempt, boolean wasInvalidated) {
        switch (action) {
            case "INVALIDATE" -> overrideScore(attempt, BigDecimal.ZERO.setScale(2));
            case "RESTORE", "FALSE_POSITIVE" -> restoreMachineScore(attempt);
            case "ACCEPT", "SCORE_OVERRIDE" -> {
                if (singleAttempt && newScore != null) {
                    overrideScore(attempt, newScore);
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
        return new ReviewResult(attempt.getReviewStatus(), attempt.getScore(), recordedScoreOf(attempt), counted);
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
    private void notifyStudent(QuizAttempt attempt, String action, String note, BigDecimal before, boolean singleAttempt) {
        String link = "/exam/" + attempt.getQuiz().getId() + "/history?attemptId=" + attempt.getId();
        boolean changed = before.compareTo(attempt.getScore()) != 0;
        String effect = changed
                ? " Điểm của lượt làm bài này được điều chỉnh từ " + formatScore(before) + " thành "
                        + formatScore(attempt.getScore()) + " (thang điểm 10)."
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
                        + (singleAttempt ? "" : " Điểm cao nhất của bạn được tính từ các lượt làm bài còn lại.")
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
