package com.lms.catalog.repository;

import com.lms.catalog.entity.CoursePostApprovalEdit;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CoursePostApprovalEditRepository extends JpaRepository<CoursePostApprovalEdit, Long> {

    Page<CoursePostApprovalEdit> findByReviewedAtIsNull(Pageable pageable);

    Page<CoursePostApprovalEdit> findByReviewedAtIsNotNull(Pageable pageable);

    List<CoursePostApprovalEdit> findByCourse_IdAndReviewedAtIsNull(Long courseId);

    long countByReviewedAtIsNull();
}
