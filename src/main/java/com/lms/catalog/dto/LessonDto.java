package com.lms.catalog.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public class LessonDto {

    /** F2.1 chỉ tạo metadata — video được nạp sau ở Giai đoạn 4 (UC34). */
    public record CreateReq(
            @NotBlank(message = "Tiêu đề bài học không được để trống")
            String title
    ) {}

    public record UpdateReq(
            @NotBlank(message = "Tiêu đề bài học không được để trống")
            String title,

            @NotNull(message = "Trạng thái Preview không được để trống")
            Boolean isPreview,

            /** Nullable — bài giảng không bắt buộc phải có mô tả. */
            String description
    ) {}

    public record ReorderReq(
            @NotEmpty(message = "Danh sách thứ tự không được để trống")
            List<Long> orderedIds
    ) {}

    /** F4.1 (UC34) — dán link YouTube công khai thay cho upload MP4 trực tiếp. */
    public record SetYoutubeReq(
            @NotBlank(message = "URL YouTube không được để trống")
            String url,
            @NotNull(message = "Bạn cần xác nhận mình có quyền sử dụng video này trước khi lưu.")
            @AssertTrue(message = "Bạn cần xác nhận mình có quyền sử dụng video này trước khi lưu.")
            Boolean rightsConfirmed
    ) {}

    public record Res(
            Long id,
            String title,
            Integer displayOrder,
            Boolean isPreview,
            String status,
            String videoSource,
            String videoUrl,
            String youtubeId,
            Integer durationSec,
            String description,
            /** Giấy phép YouTube ("youtube" / "creativeCommon"); null nếu không phải video YouTube. */
            String youtubeLicense,
            /** Giảng viên đã xác nhận có quyền dùng video chưa (bài cũ trước 13/12/2026 là false). */
            Boolean youtubeRightsConfirmed
    ) {}
}
