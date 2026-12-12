package com.lms.dubbing.controller;

import com.lms.dubbing.dto.DubbingQualityDto.TrackDetail;
import com.lms.dubbing.dto.DubbingQualityDto.TrackSummary;
import com.lms.dubbing.service.DubbingQualityService;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Giảng viên xem câu lồng tiếng AI cần kiểm tra lại trong khóa của mình. */
@RestController
@RequestMapping("/api/v1/instructor/courses/{courseId}/dubbing-quality")
@RequiredArgsConstructor
@PreAuthorize("hasRole('INSTRUCTOR')")
public class InstructorDubbingQualityController {

    private final DubbingQualityService dubbingQualityService;

    @GetMapping
    public ResponseEntity<List<TrackSummary>> summarize(Principal principal, @PathVariable Long courseId) {
        return ResponseEntity.ok(dubbingQualityService.summarize(principal.getName(), courseId));
    }

    @GetMapping("/lessons/{lessonId}")
    public ResponseEntity<TrackDetail> detail(
            Principal principal, @PathVariable Long courseId, @PathVariable Long lessonId, @RequestParam String language) {
        return ResponseEntity.ok(dubbingQualityService.detail(principal.getName(), courseId, lessonId, language));
    }
}
