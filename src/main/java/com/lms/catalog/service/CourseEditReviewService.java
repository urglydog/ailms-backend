package com.lms.catalog.service;

import com.lms.catalog.dto.CourseEditReviewDto.Res;
import com.lms.catalog.entity.Course;
import com.lms.catalog.entity.CoursePostApprovalEdit;
import com.lms.catalog.repository.CourseRepository;
import com.lms.catalog.repository.CoursePostApprovalEditRepository;
import com.lms.common.enums.CourseStatus;
import com.lms.common.exception.BusinessRuleViolationException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.common.util.CacheEvictionHelper;
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * C2 (13/12/2026) — theo dõi khóa học bị sửa SAU khi đã xuất bản. Khóa vẫn hiển thị cho học viên; quản trị viên xem
 * nội dung cũ → mới trong danh sách riêng, bấm "Đã xem" hoặc đưa khóa về trạng thái chờ duyệt.
 */
@Service
@RequiredArgsConstructor
public class CourseEditReviewService {

    public static final String TITLE = "TITLE";
    public static final String DESCRIPTION = "DESCRIPTION";
    public static final String THUMBNAIL = "THUMBNAIL";
    public static final String VIDEO = "VIDEO";

    private final CoursePostApprovalEditRepository repository;
    private final CourseRepository courseRepository;
    private final CacheEvictionHelper cacheEvictionHelper;

    /** Ghi một thay đổi — chỉ khi khóa đang PUBLISHED và giá trị thật sự khác (chuỗi rỗng coi như không có). */
    @Transactional
    public void record(Course course, String editorEmail, String field, String oldValue, String newValue) {
        if (course == null || course.getStatus() != CourseStatus.PUBLISHED) return;
        if (Objects.equals(blankToNull(oldValue), blankToNull(newValue))) return;
        CoursePostApprovalEdit edit = new CoursePostApprovalEdit();
        edit.setCourse(course);
        edit.setFieldName(field);
        edit.setOldValue(oldValue);
        edit.setNewValue(newValue);
        edit.setEditedBy(editorEmail);
        repository.save(edit);
    }

    @Transactional(readOnly = true)
    public Page<Res> list(boolean reviewed, Pageable pageable) {
        Page<CoursePostApprovalEdit> page = reviewed
                ? repository.findByReviewedAtIsNotNull(pageable)
                : repository.findByReviewedAtIsNull(pageable);
        return page.map(this::toRes);
    }

    @Transactional(readOnly = true)
    public long countPending() {
        return repository.countByReviewedAtIsNull();
    }

    @Transactional
    public Res markReviewed(Long id, String adminEmail) {
        CoursePostApprovalEdit edit = load(id);
        if (edit.getReviewedAt() == null) {
            edit.setReviewedAt(LocalDateTime.now());
            edit.setReviewedBy(adminEmail);
            repository.save(edit);
        }
        return toRes(edit);
    }

    /** Đưa khóa về "Chờ duyệt" (ẩn khỏi học viên mới, học viên đã ghi danh vẫn học được) và đóng mọi mục chưa xem của khóa. */
    @Transactional
    public Res pullBackToReview(Long id, String adminEmail) {
        CoursePostApprovalEdit edit = load(id);
        Course course = edit.getCourse();
        if (course.getStatus() != CourseStatus.PUBLISHED) {
            throw new BusinessRuleViolationException("Chỉ có thể đưa về chờ duyệt khóa học đang được xuất bản.");
        }
        course.setStatus(CourseStatus.PENDING);
        courseRepository.save(course);
        LocalDateTime now = LocalDateTime.now();
        for (CoursePostApprovalEdit open : repository.findByCourse_IdAndReviewedAtIsNull(course.getId())) {
            open.setReviewedAt(now);
            open.setReviewedBy(adminEmail);
            repository.save(open);
        }
        cacheEvictionHelper.evictCourseCacheAfterCommit(course.getSlug());
        return toRes(edit);
    }

    private CoursePostApprovalEdit load(Long id) {
        return repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("CoursePostApprovalEdit", id));
    }

    private Res toRes(CoursePostApprovalEdit e) {
        Course c = e.getCourse();
        return new Res(
                e.getId(),
                c.getId(),
                c.getTitle(),
                c.getSlug(),
                c.getStatus() == null ? null : c.getStatus().name(),
                c.getInstructor() == null ? null : c.getInstructor().getFullName(),
                e.getFieldName(),
                e.getOldValue(),
                e.getNewValue(),
                e.getEditedBy(),
                e.getCreatedAt() == null ? null : e.getCreatedAt().toString(),
                e.getReviewedAt() != null);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
