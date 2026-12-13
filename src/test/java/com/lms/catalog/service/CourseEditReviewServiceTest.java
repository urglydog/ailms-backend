package com.lms.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lms.catalog.entity.Course;
import com.lms.catalog.entity.CoursePostApprovalEdit;
import com.lms.catalog.repository.CourseRepository;
import com.lms.catalog.repository.CoursePostApprovalEditRepository;
import com.lms.common.enums.CourseStatus;
import com.lms.common.exception.BusinessRuleViolationException;
import com.lms.common.util.CacheEvictionHelper;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CourseEditReviewServiceTest {

    @Mock private CoursePostApprovalEditRepository repository;
    @Mock private CourseRepository courseRepository;
    @Mock private CacheEvictionHelper cacheEvictionHelper;

    @InjectMocks private CourseEditReviewService service;

    private Course course;

    @BeforeEach
    void setUp() {
        course = new Course();
        course.setTitle("Khóa A");
        course.setSlug("khoa-a");
        course.setStatus(CourseStatus.PUBLISHED);
    }

    @Test
    void record_khoaDaXuatBan_ghiThayDoi() {
        service.record(course, "gv@x.vn", CourseEditReviewService.TITLE, "Cũ", "Mới");

        verify(repository).save(any(CoursePostApprovalEdit.class));
    }

    @Test
    void record_khoaChuaXuatBan_khongGhi() {
        course.setStatus(CourseStatus.DRAFT);

        service.record(course, "gv@x.vn", CourseEditReviewService.TITLE, "Cũ", "Mới");

        verify(repository, never()).save(any());
    }

    @Test
    void record_giaTriKhongDoi_khongGhi() {
        service.record(course, "gv@x.vn", CourseEditReviewService.DESCRIPTION, "Giống", "Giống");
        service.record(course, "gv@x.vn", CourseEditReviewService.DESCRIPTION, null, "  ");

        verify(repository, never()).save(any());
    }

    @Test
    void markReviewed_datThoiDiemVaNguoiXem() {
        CoursePostApprovalEdit edit = new CoursePostApprovalEdit();
        edit.setCourse(course);
        edit.setFieldName(CourseEditReviewService.TITLE);
        when(repository.findById(5L)).thenReturn(Optional.of(edit));

        var res = service.markReviewed(5L, "admin@x.vn");

        assertThat(res.reviewed()).isTrue();
        assertThat(edit.getReviewedBy()).isEqualTo("admin@x.vn");
    }

    @Test
    void pullBackToReview_khoaVeChoDuyetVaDongMucChuaXem() {
        CoursePostApprovalEdit edit = new CoursePostApprovalEdit();
        edit.setCourse(course);
        edit.setFieldName(CourseEditReviewService.VIDEO);
        when(repository.findById(5L)).thenReturn(Optional.of(edit));
        when(repository.findByCourse_IdAndReviewedAtIsNull(any())).thenReturn(List.of(edit));

        service.pullBackToReview(5L, "admin@x.vn");

        assertThat(course.getStatus()).isEqualTo(CourseStatus.PENDING);
        assertThat(edit.getReviewedAt()).isNotNull();
        verify(courseRepository).save(course);
    }

    @Test
    void pullBackToReview_khoaKhongPhaiPublished_nemLoi() {
        course.setStatus(CourseStatus.ARCHIVED);
        CoursePostApprovalEdit edit = new CoursePostApprovalEdit();
        edit.setCourse(course);
        when(repository.findById(5L)).thenReturn(Optional.of(edit));

        assertThatThrownBy(() -> service.pullBackToReview(5L, "admin@x.vn"))
                .isInstanceOf(BusinessRuleViolationException.class);
    }
}
