package com.lms.catalog.dto;

public class CourseEditReviewDto {

    private CourseEditReviewDto() {}

    public record Res(
            Long id,
            Long courseId,
            String courseTitle,
            String courseSlug,
            String courseStatus,
            String instructorName,
            /** TITLE / DESCRIPTION / THUMBNAIL / VIDEO. */
            String field,
            String oldValue,
            String newValue,
            String editedBy,
            /** ISO-8601. */
            String createdAt,
            boolean reviewed
    ) {}
}
