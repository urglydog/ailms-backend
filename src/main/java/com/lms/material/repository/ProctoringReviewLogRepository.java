package com.lms.material.repository;

import com.lms.material.entity.ProctoringReviewLog;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ProctoringReviewLogRepository extends JpaRepository<ProctoringReviewLog, Long> {
    List<ProctoringReviewLog> findByAttemptIdOrderByCreatedAtDesc(Long attemptId);
}
