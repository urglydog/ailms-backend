package com.lms.catalog.entity;

import com.lms.common.entity.BaseEntity;
import jakarta.persistence.*;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/**
 * Một lần giảng viên sửa khóa học ĐÃ xuất bản (C2, 13/12/2026): khóa vẫn hiển thị cho học viên, nhưng quản trị viên
 * thấy nội dung cũ và mới trong danh sách "Đã sửa sau khi duyệt" rồi bấm "Đã xem" hoặc đưa khóa về chờ duyệt.
 */
@Entity
@Table(name = "course_post_approval_edits")
@Getter
@Setter
public class CoursePostApprovalEdit extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "course_id", nullable = false)
    private Course course;

    /** TITLE / DESCRIPTION / THUMBNAIL / VIDEO. */
    @Column(name = "field_name", nullable = false, length = 30)
    private String fieldName;

    @Column(name = "old_value", columnDefinition = "TEXT")
    private String oldValue;

    @Column(name = "new_value", columnDefinition = "TEXT")
    private String newValue;

    @Column(name = "edited_by")
    private String editedBy;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    @Column(name = "reviewed_by")
    private String reviewedBy;
}
