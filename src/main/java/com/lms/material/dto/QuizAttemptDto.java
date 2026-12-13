package com.lms.material.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public class QuizAttemptDto {

    public record OptionDto(
            Long id,
            String content
    ) {}

    public record QuestionDto(
            Long id,
            String content,
            Integer displayOrder,
            Boolean isMultipleChoice,
            List<OptionDto> options
    ) {}

    /** Thông tin bài thi hiển thị TRƯỚC khi bắt đầu (C3, 13/12/2026): lấy từ máy chủ thay vì từ tham số trên địa chỉ trang. */
    public record QuizInfoRes(
            Long quizId,
            String title,
            /** Số câu học viên sẽ gặp (số câu rút ngẫu nhiên nếu bài cấu hình rút ngẫu nhiên). */
            Integer questionCount,
            Integer durationMinutes,
            Integer maxAttempts,
            /** ISO-8601, null = không giới hạn. */
            String startTime,
            String endTime,
            Boolean isProctored
    ) {}

    public record StartRes(
            Long attemptId,
            Long quizId,
            List<QuestionDto> questions,
            Boolean isProctored,
            Integer maxViolations,
            Integer durationMinutes,
            LocalDateTime startedAt,
            /** Số vi phạm đã ghi nhận của lượt thi này — để FE hiển thị đúng khi học viên thoát ra rồi vào làm tiếp (trước đây luôn hiện 0 cho tới vi phạm kế tiếp). */
            Integer violationCount,
            /** Số giây còn lại theo đồng hồ máy chủ (null = không giới hạn giờ). Client đếm ngược theo số này để không phụ thuộc giờ hay múi giờ của máy thí sinh. */
            Integer remainingSeconds
    ) {}


    public record SubmitReq(
            // Key: quizQuestionId, Value: list of selectedOptionIds
            Map<Long, List<Long>> answers
    ) {}

    public record AnswerDetailDto(
            Long questionId,
            String content,
            String topicTag,
            Integer videoTimestamp,
            Long referenceLessonId,
            List<Long> selectedOptionIds,
            List<Long> correctOptionIds,
            Boolean isCorrect,
            List<OptionDto> options
    ) {}

    public record SubmitRes(
            Long attemptId,
            BigDecimal score,
            Integer correctCount,
            Integer totalQuestions,
            List<AnswerDetailDto> details,
            Boolean isArchived,
            String aiRiskLevel,
            String aiRiskExplanation,
            /** true khi bài nộp sau hạn làm bài: lượt thi được đóng và không tính điểm. */
            Boolean timedOut
    ) {}

    /** UC-ANTICHEAT — request FE gửi khi bắt được 1 vi phạm (tab-switch, copy/paste, DevTools,
     * idle, âm thanh, Gemini Vision flag...). {@code clientOffsetSec} (27/09/2026, sửa lỗi lệch
     * ~5s) là offset FE tự tính tại thời điểm phát hiện, cùng đồng hồ với lúc bắt đầu ghi hình —
     * chính xác hơn suy ngược qua {@code submittedAt} phía BE (xem
     * {@code InstructorProctoringController.getAttemptDetail}). */
    public record ViolationReq(
            String type,
            String detail,
            Integer clientOffsetSec
    ) {}

    public record ViolationRes(
            Integer violationCount,
            Integer maxViolations,
            Boolean shouldAutoSubmit
    ) {}

    /** Request chụp khung hình webcam định kỳ để AI-worker xác minh bằng Gemini Vision. */
    public record ProctorFrameReq(
            String imageBase64,
            String mimeType,
            Integer clientOffsetSec
    ) {}

    public record ProctorFrameRes(
            Integer personCount,
            String gazeDirection,
            Boolean flagged,
            Integer violationCount,
            Integer maxViolations,
            Boolean shouldAutoSubmit
    ) {}

    public record ExplainReq(
            Long questionId,
            Long selectedOptionId
    ) {}

    public record ExplainRes(
            String explanation
    ) {}

    public record HistoryRes(
            Long id,
            BigDecimal score,
            Integer correctCount,
            Integer totalQuestions,
            LocalDateTime submittedAt,
            Long quizId,
            String status,
            Boolean isArchived,
            Boolean allowReview,
            /** Điểm máy chấm, chỉ có khi giảng viên đã sửa hoặc hủy điểm của lượt này (lúc đó {@code score} là điểm chính thức). */
            BigDecimal originalScore,
            /** NONE | ACCEPTED | FALSE_POSITIVE | INVALIDATED. */
            String reviewStatus,
            String reviewNote
    ) {}
}
