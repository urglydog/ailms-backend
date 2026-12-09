package com.lms.material.entity;

import com.lms.common.entity.BaseEntity;
import com.lms.auth.entity.User;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

/**
 * Mot lan lam bai Quiz.
 *
 * <p>BR-QUIZ-01: hoc vien lam lai <b>khong gioi han so lan</b> va he thong luu
 * <b>toan bo</b> lich su - vi vay <b>KHONG</b> dat UNIQUE tren (user_id, quiz_id).
 * Diem tinh theo ty le cau dung, thang diem 10.
 *
 * <p>BR-PROGRESS-04: diem hien trong bao cao tien do la MAX(score) tren <b>moi bo
 * Quiz</b> cua khoa hoc do, khong tach theo tung bo hay tung ngon ngu.
 */
@Entity
@Table(name = "quiz_attempts")
@Getter
@Setter
public class QuizAttempt extends BaseEntity {

    /** Thang diem 10 (BR-QUIZ-01). */
    @Column(name = "score", nullable = false, precision = 4, scale = 2)
    private BigDecimal score;

    @Column(name = "total_questions", nullable = false)
    private Integer totalQuestions;

    @Column(name = "correct_count", nullable = false)
    private Integer correctCount;

    @Column(name = "submitted_at", nullable = false)
    private LocalDateTime submittedAt;

    @Column(name = "status", nullable = false)
    private String status = "IN_PROGRESS";

    /** Tổng số vi phạm đã ghi nhận (server-side, xem {@link QuizAttemptViolation}) — nguồn thật
     * để so với {@code Quiz.maxViolations}, khác hẳn trước đây chỉ đếm ở FE/localStorage. */
    @Column(name = "violation_count", nullable = false)
    private Integer violationCount = 0;

    /** Composite Risk Score do Gemini suy luận tổng hợp toàn bộ tín hiệu hành vi lúc nộp bài
     * (mục 1.5 plan) — LOW/MEDIUM/HIGH. NULL nếu quiz không {@code isProctored}. */
    @Column(name = "ai_risk_level", length = 10)
    private String aiRiskLevel;

    @Column(name = "ai_risk_explanation", columnDefinition = "TEXT")
    private String aiRiskExplanation;

    /** WEB | MOBILE — nền tảng thí sinh dùng khi bắt đầu lượt thi (header {@code X-Client-Platform}); dữ liệu cũ = WEB. */
    @Column(name = "client_platform", nullable = false, length = 10)
    private String clientPlatform = "WEB";

    /** NONE | ACCEPTED | FALSE_POSITIVE | INVALIDATED — kết luận của giảng viên sau khi xem giám sát. */
    @Column(name = "review_status", nullable = false, length = 20)
    private String reviewStatus = "NONE";

    @Column(name = "reviewed_by")
    private Long reviewedBy;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    @Column(name = "review_note", length = 1000)
    private String reviewNote;

    /** Điểm máy chấm trước khi giảng viên sửa hoặc hủy kết quả; NULL = chưa bị sửa. */
    @Column(name = "original_score", precision = 4, scale = 2)
    private BigDecimal originalScore;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "quiz_id", nullable = false)
    private Quiz quiz;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;
}
