package com.lms.material.controller;

import com.lms.catalog.entity.Course;
import com.lms.catalog.repository.CourseRepository;
import com.lms.certificate.repository.CertificateRepository;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.material.entity.Quiz;
import com.lms.material.entity.QuizAttempt;
import com.lms.material.entity.QuizAttemptViolation;
import com.lms.material.repository.ProctoringRecordingRepository;
import com.lms.material.repository.QuizAttemptRepository;
import com.lms.material.repository.QuizAttemptViolationRepository;
import com.lms.material.repository.QuizRepository;
import com.lms.material.service.ProctoringReviewService;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * UC-ANTICHEAT (25/09/2026, rút gọn IA 26/09/2026) — màn hình "Giám sát thi" cho giảng viên.
 *
 * <p><b>Bug UX thật đã sửa</b>: thiết kế ban đầu tách 2 bước (chọn khoá → chọn quiz → mới thấy
 * lượt thi) qua 2 endpoint riêng (`courses/{id}/quizzes` rồi `quizzes/{id}/attempts`) — quá nhiều
 * bước để xem dữ liệu 1 bài thi cụ thể, theo đúng phản hồi thật của giảng viên dùng thử. Gộp còn
 * ĐÚNG 1 endpoint `courses/{courseId}/attempts` trả về TẤT CẢ lượt thi (đã gộp cả tên quiz vào
 * từng dòng) của mọi quiz có giám sát trong 1 khoá — FE giờ chỉ cần course context (đã có sẵn từ
 * URL trang sửa khoá học) + 1 lần gọi API, không cần màn hình trung gian "chọn quiz" nữa.
 *
 * <p>KHÔNG mở rộng {@code InstructorGradebookController} — Gradebook chỉ có điểm số tổng hợp
 * (chỉ lượt gần nhất/cao nhất mỗi học viên), không hợp để nhét thêm video/timeline. Logic đặt
 * thẳng trong controller, đúng phong cách {@code InstructorGradebookController} (inner DTO
 * {@code @Data @Builder}) thay vì tách service riêng.
 */
@RestController
@RequestMapping("/api/v1/instructor/proctoring")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('STUDENT', 'INSTRUCTOR')")
public class InstructorProctoringController {

    private final CourseRepository courseRepository;
    private final QuizRepository quizRepository;
    private final QuizAttemptRepository quizAttemptRepository;
    private final QuizAttemptViolationRepository quizAttemptViolationRepository;
    private final ProctoringRecordingRepository proctoringRecordingRepository;
    private final ProctoringReviewService proctoringReviewService;
    private final CertificateRepository certificateRepository;
    private final com.lms.material.repository.ProctoringReviewLogRepository reviewLogRepository;

    /** Danh sách TẤT CẢ lượt thi (đã nộp) của mọi quiz có bật giám sát trong 1 khoá học, gộp sẵn
     * tên quiz vào từng dòng — không cần màn hình trung gian "chọn quiz" nữa. Sắp xếp mới nhất
     * trước. */
    @GetMapping("/courses/{courseId}/attempts")
    @Transactional(readOnly = true)
    public ResponseEntity<List<AttemptSummaryDto>> getAttempts(
            Principal principal,
            @PathVariable Long courseId,
            @RequestParam(required = false) String platform,
            @RequestParam(required = false) String reviewStatus,
            @RequestParam(required = false) String risk) {
        Course course = loadOwnedCourse(courseId, principal.getName());
        List<Quiz> quizzes = quizRepository.findByMaterialGeneration_Course_IdAndIsProctoredTrue(course.getId());

        List<AttemptSummaryDto> result = quizzes.stream()
                .flatMap(q -> quizAttemptRepository.findByQuiz_IdAndStatusOrderBySubmittedAtDesc(q.getId(), "COMPLETED").stream()
                        // Bộ lọc tùy chọn: nền tảng thi (WEB/MOBILE), trạng thái duyệt, mức rủi ro AI.
                        .filter(a -> matches(platform, a.getClientPlatform()))
                        .filter(a -> matches(reviewStatus, a.getReviewStatus()))
                        .filter(a -> matches(risk, a.getAiRiskLevel()))
                        .map(a -> AttemptSummaryDto.builder()
                                .attemptId(a.getId())
                                // MaterialGeneration.title thường NULL (instructor chưa đặt tên
                                // riêng) — cùng quy ước fallback "không tên" đã dùng ở Workspace
                                // học liệu (CourseMaterialsManager.tsx), tránh hiện ID vô nghĩa
                                // kiểu "Bài thi #3" (bug UX thật đã bị phản ánh, 26/09/2026).
                                .quizTitle(q.getMaterialGeneration().getTitle() != null
                                        ? q.getMaterialGeneration().getTitle() : "Đề thi không tên")
                                .studentName(a.getUser().getFullName())
                                .studentEmail(a.getUser().getEmail())
                                .submittedAt(a.getSubmittedAt())
                                .violationCount(a.getViolationCount())
                                .aiRiskLevel(a.getAiRiskLevel())
                                .clientPlatform(a.getClientPlatform())
                                .reviewStatus(a.getReviewStatus())
                                .score(a.getScore())
                                .hasRecording(proctoringRecordingRepository.findByAttempt_Id(a.getId()).isPresent())
                                .build()))
                .sorted((a, b) -> {
                    if (a.getSubmittedAt() == null || b.getSubmittedAt() == null) return 0;
                    return b.getSubmittedAt().compareTo(a.getSubmittedAt());
                })
                .toList();

        return ResponseEntity.ok(result);
    }

    @GetMapping("/attempts/{attemptId}")
    @Transactional(readOnly = true)
    public ResponseEntity<AttemptDetailDto> getAttemptDetail(Principal principal, @PathVariable Long attemptId) {
        QuizAttempt attempt = quizAttemptRepository.findById(attemptId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizAttempt", attemptId));
        loadOwnedCourse(attempt.getQuiz().getMaterialGeneration().getCourse().getId(), principal.getName());

        var recording = proctoringRecordingRepository.findByAttempt_Id(attemptId).orElse(null);
        List<QuizAttemptViolation> violations = quizAttemptViolationRepository.findByAttempt_IdOrderByCreatedAtAsc(attemptId);
        LocalDateTime tempStartedAt = attempt.getCreatedAt();
        if (recording != null && attempt.getSubmittedAt() != null && recording.getDurationSec() != null) {
            tempStartedAt = attempt.getSubmittedAt().minusSeconds(recording.getDurationSec());
        }
        final LocalDateTime startedAt = tempStartedAt;

        // (27/09/2026, sửa lỗi lệch ~5s) — ưu tiên `offsetSec` FE tự tính tại thời điểm phát hiện
        // (cùng đồng hồ với lúc video bắt đầu ghi); công thức suy ngược qua `submittedAt` bên dưới
        // chỉ còn dùng cho vi phạm cũ ghi TRƯỚC bản vá này (không có `offsetSec`), vốn không chính
        // xác vì `submittedAt` bị chốt sớm hơn thời điểm FE thật sự dừng ghi hình.
        List<ViolationMarkerDto> markers = violations.stream().map(v -> ViolationMarkerDto.builder()
                        .id(v.getId())
                        .dismissed(v.isDismissed())
                        .source(v.getSource())
                        .type(v.getType())
                        .detail(v.getDetail())
                        .offsetSec(v.getOffsetSec() != null ? v.getOffsetSec()
                                : startedAt != null ? Duration.between(startedAt, v.getCreatedAt()).getSeconds() : 0)
                        .build())
                .toList();

        return ResponseEntity.ok(AttemptDetailDto.builder()
                .attemptId(attempt.getId())
                .studentName(attempt.getUser().getFullName())
                .studentEmail(attempt.getUser().getEmail())
                .submittedAt(attempt.getSubmittedAt())
                .violationCount(attempt.getViolationCount())
                .aiRiskLevel(attempt.getAiRiskLevel())
                .aiRiskExplanation(attempt.getAiRiskExplanation())
                .clientPlatform(attempt.getClientPlatform())
                .reviewStatus(attempt.getReviewStatus())
                .reviewNote(attempt.getReviewNote())
                .reviewedAt(attempt.getReviewedAt())
                .score(attempt.getScore())
                .reviewScore(proctoringReviewService.recordedScoreOf(attempt))
                .singleAttempt(ProctoringReviewService.isSingleAttempt(attempt.getQuiz()))
                .machineScore(attempt.getOriginalScore() != null ? attempt.getOriginalScore() : attempt.getScore())
                .studentHasCertificate(certificateRepository.existsByStudent_IdAndCourse_Id(
                        attempt.getUser().getId(), attempt.getQuiz().getMaterialGeneration().getCourse().getId()))
                .videoUrl(recording != null ? recording.getVideoUrl() : null)
                .durationSec(recording != null ? recording.getDurationSec() : null)
                .violations(markers)
                .build());
    }

    /** Giảng viên ghi nhận kết luận cho lượt thi: ACCEPT (có thể kèm điểm) / INVALIDATE / RESTORE (và FALSE_POSITIVE, SCORE_OVERRIDE cũ). Tác dụng lên điểm: xem {@link ProctoringReviewService}. */
    @PostMapping("/attempts/{attemptId}/review")
    public ResponseEntity<ProctoringReviewService.ReviewResult> review(
            Principal principal, @PathVariable Long attemptId, @RequestBody ReviewReq req) {
        return ResponseEntity.ok(proctoringReviewService.review(
                principal.getName(), attemptId, req.action(), req.note(), req.scoreOverride()));
    }

    /** Đánh dấu (hoặc bỏ đánh dấu) 1 cảnh báo là báo nhầm; số vi phạm của lượt thi được tính lại. */
    @PostMapping("/attempts/{attemptId}/violations/{violationId}/dismiss")
    public ResponseEntity<ProctoringReviewService.ReviewResult> dismissViolation(
            Principal principal, @PathVariable Long attemptId, @PathVariable Long violationId,
            @RequestBody Map<String, Boolean> body) {
        boolean dismissed = body == null || !Boolean.FALSE.equals(body.get("dismissed"));
        return ResponseEntity.ok(proctoringReviewService.setViolationDismissed(
                principal.getName(), attemptId, violationId, dismissed));
    }

    /** Nhật ký duyệt của 1 lượt thi (mới nhất trước). */
    @GetMapping("/attempts/{attemptId}/review-log")
    @Transactional(readOnly = true)
    public ResponseEntity<List<ReviewLogDto>> reviewLog(Principal principal, @PathVariable Long attemptId) {
        QuizAttempt attempt = quizAttemptRepository.findById(attemptId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizAttempt", attemptId));
        loadOwnedCourse(attempt.getQuiz().getMaterialGeneration().getCourse().getId(), principal.getName());
        return ResponseEntity.ok(reviewLogRepository.findByAttemptIdOrderByCreatedAtDesc(attemptId).stream()
                .map(l -> new ReviewLogDto(l.getAction(), l.getNote(), l.getScoreBefore(), l.getScoreAfter(), l.getCreatedAt()))
                .toList());
    }

    private static boolean matches(String filter, String actual) {
        return filter == null || filter.isBlank() || filter.equalsIgnoreCase(actual);
    }

    public record ReviewReq(String action, String note, BigDecimal scoreOverride) {}

    public record ReviewLogDto(String action, String note, BigDecimal scoreBefore, BigDecimal scoreAfter, LocalDateTime createdAt) {}

    private Course loadOwnedCourse(Long courseId, String instructorEmail) {
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course", courseId));
        if (!course.getInstructor().getEmail().equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Chỉ giảng viên sở hữu khóa học mới xem được màn hình giám sát thi");
        }
        return course;
    }

    @Data
    @Builder
    public static class AttemptSummaryDto {
        private Long attemptId;
        private String quizTitle;
        private String studentName;
        private String studentEmail;
        private LocalDateTime submittedAt;
        private Integer violationCount;
        private String aiRiskLevel;
        /** WEB | MOBILE — nền tảng thí sinh dùng; bản ghi hình gắn theo lượt thi nên lọc được video web/mobile. */
        private String clientPlatform;
        /** NONE | ACCEPTED | FALSE_POSITIVE | INVALIDATED. */
        private String reviewStatus;
        private BigDecimal score;
        private boolean hasRecording;
    }

    @Data
    @Builder
    public static class ViolationMarkerDto {
        private Long id;
        private boolean dismissed;
        /** CLIENT = do trình duyệt/ứng dụng của thí sinh gửi (không tự kiểm chứng được); FRAME = máy chủ phân tích ảnh webcam. */
        private String source;
        private String type;
        private String detail;
        private long offsetSec;
    }

    @Data
    @Builder
    public static class AttemptDetailDto {
        private Long attemptId;
        private String studentName;
        private String studentEmail;
        private LocalDateTime submittedAt;
        private Integer violationCount;
        private String aiRiskLevel;
        private String aiRiskExplanation;
        private String clientPlatform;
        private String reviewStatus;
        private String reviewNote;
        private LocalDateTime reviewedAt;
        /** Điểm chính thức hiện tại (thang 10). */
        private BigDecimal score;
        /** Điểm máy chấm; khác {@code score} khi giảng viên đã sửa hoặc hủy điểm. */
        private BigDecimal machineScore;
        /** Bài thi một lần: điểm giảng viên nhập sẽ thành điểm chính thức. */
        private boolean singleAttempt;
        /** Bài nhiều lần: điểm giảng viên chỉ ghi nhận; null nếu chưa ghi nhận. */
        private BigDecimal reviewScore;
        /** Học viên đã được cấp chứng chỉ khóa này (đổi điểm không tự thu hồi chứng chỉ). */
        private boolean studentHasCertificate;
        private String videoUrl;
        private Integer durationSec;
        private List<ViolationMarkerDto> violations;
    }
}
