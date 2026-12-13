package com.lms.catalog.controller;

import com.lms.catalog.dto.CourseEditReviewDto.Res;
import com.lms.catalog.service.CourseEditReviewService;
import java.security.Principal;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** C2 — danh sách khóa học đã sửa sau khi xuất bản, chỉ dành cho quản trị viên. */
@RestController
@RequestMapping("/api/v1/courses/moderation/edits")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class CourseEditReviewController {

    private final CourseEditReviewService service;

    @GetMapping
    public ResponseEntity<Page<Res>> list(
            @RequestParam(defaultValue = "false") boolean reviewed,
            @PageableDefault(size = 10, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(service.list(reviewed, pageable));
    }

    @GetMapping("/count")
    public ResponseEntity<Map<String, Long>> count() {
        return ResponseEntity.ok(Map.of("pending", service.countPending()));
    }

    @PostMapping("/{id}/reviewed")
    public ResponseEntity<Res> markReviewed(Principal principal, @PathVariable Long id) {
        return ResponseEntity.ok(service.markReviewed(id, principal.getName()));
    }

    @PostMapping("/{id}/pull-back")
    public ResponseEntity<Res> pullBack(Principal principal, @PathVariable Long id) {
        return ResponseEntity.ok(service.pullBackToReview(id, principal.getName()));
    }
}
