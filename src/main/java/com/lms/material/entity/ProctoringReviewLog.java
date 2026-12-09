package com.lms.material.entity;

import com.lms.common.entity.BaseEntity;
import jakarta.persistence.*;
import java.math.BigDecimal;
import lombok.Getter;
import lombok.Setter;

/** Nhật ký mỗi thao tác duyệt giám sát thi của giảng viên (ai, làm gì, lý do, điểm trước/sau). */
@Entity
@Table(name = "proctoring_review_logs")
@Getter
@Setter
public class ProctoringReviewLog extends BaseEntity {

    @Column(name = "attempt_id", nullable = false)
    private Long attemptId;

    @Column(name = "reviewer_id", nullable = false)
    private Long reviewerId;

    /** ACCEPT | FALSE_POSITIVE | INVALIDATE | SCORE_OVERRIDE | DISMISS_VIOLATION | RESTORE_VIOLATION. */
    @Column(name = "action", nullable = false, length = 30)
    private String action;

    @Column(name = "note", length = 1000)
    private String note;

    @Column(name = "score_before", precision = 4, scale = 2)
    private BigDecimal scoreBefore;

    @Column(name = "score_after", precision = 4, scale = 2)
    private BigDecimal scoreAfter;
}
