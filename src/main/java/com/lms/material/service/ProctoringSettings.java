package com.lms.material.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Cấu hình giám sát thi. Mọi giá trị đổi được bằng biến môi trường, không cần build lại image
 * (đường quay lui nhanh khi có sai lệch sau phát hành).
 *
 * <ul>
 *   <li>{@code PROCTORING_VIOLATION_TYPES_ENFORCE=false}: về hành vi cũ, nhận mọi chuỗi {@code type}.</li>
 *   <li>{@code PROCTORING_VIOLATION_TYPES_ADVISORY}: các loại chỉ GHI NHẬN cho giảng viên xem, KHÔNG cộng vào số đếm
 *       tự nộp bài (mặc định: các tín hiệu thị giác mới chưa hiệu chỉnh). Đặt rỗng để mọi loại đều tính.</li>
 *   <li>{@code PROCTORING_FRAME_ANALYSIS_ENABLED}: cho phép gửi khung hình webcam tới AI-worker (Gemini) phân tích. MẶC ĐỊNH
 *       TẮT (13/12/2026): ảnh khuôn mặt người thi không rời máy chủ. Không có mặt / nhiều mặt do trình duyệt tự phát hiện
 *       và ghi dạng gợi ý. Bật lại thì phải sửa chữ ở trang quy định thi và chính sách riêng tư.</li>
 *   <li>{@code PROCTORING_FRAME_MAX_CONCURRENT}: số lời gọi phân tích khung hình chạy đồng thời tối đa.</li>
 *   <li>{@code PROCTORING_FRAME_CONNECT_TIMEOUT_MS} / {@code PROCTORING_FRAME_READ_TIMEOUT_MS}: thời gian chờ AI-worker.</li>
 * </ul>
 */
@Component
@Getter
@Setter
public class ProctoringSettings {

    /** true: loại vi phạm lạ bị từ chối (400). false: nhận mọi chuỗi như trước đây. */
    @Value("${proctoring.violation-types.enforce:true}")
    private boolean violationTypesEnforce = true;

    /** Danh sách loại (phân tách bằng dấu phẩy) chỉ ghi nhận, không cộng vào số đếm vi phạm / tự nộp bài. */
    @Value("${proctoring.violation-types.advisory:EYE_GAZE_AWAY,LIP_MOVEMENT,TALKING_DETECTED,PHONE_DETECTED,BOOK_DETECTED,SOUND_DETECTED,GAZE_UNKNOWN,NO_FACE,MULTIPLE_FACES,GAZE_AWAY}")
    private String violationTypesAdvisory = "EYE_GAZE_AWAY,LIP_MOVEMENT,TALKING_DETECTED,PHONE_DETECTED,BOOK_DETECTED,SOUND_DETECTED,GAZE_UNKNOWN,NO_FACE,MULTIPLE_FACES,GAZE_AWAY";

    /** false (mặc định): máy chủ không nhận ảnh webcam, kể cả từ bản FE cũ còn nằm trong bộ nhớ đệm trình duyệt. */
    @Value("${proctoring.frame.analysis-enabled:false}")
    private boolean frameAnalysisEnabled = false;

    @Value("${proctoring.frame.max-concurrent:8}")
    private int frameMaxConcurrent = 8;

    @Value("${proctoring.frame.connect-timeout-ms:2000}")
    private int frameConnectTimeoutMs = 2000;

    @Value("${proctoring.frame.read-timeout-ms:8000}")
    private int frameReadTimeoutMs = 8000;

    /** Số khung hình webcam tối đa máy chủ nhận phân tích cho mỗi lượt thi (FE gửi ≥30 giây/lần nên 400 đủ cho ~3 giờ). */
    @Value("${proctoring.frame.max-per-attempt:400}")
    private int frameMaxPerAttempt = 400;

    /** Khoảng cách tối thiểu giữa 2 khung hình của cùng lượt thi (ms); gửi dồn hơn thì bỏ qua. */
    @Value("${proctoring.frame.min-interval-ms:10000}")
    private int frameMinIntervalMs = 10000;

    /** Cùng 1 loại vi phạm trong cửa sổ này (giây) chỉ ghi 1 lần; 0 = tắt chống ghi dồn. */
    @Value("${proctoring.violation.dedupe-seconds:20}")
    private int violationDedupeSeconds = 20;

    /** {@code true} nếu loại này chỉ để giảng viên xem, không tính vào số đếm tự nộp bài. */
    public boolean isAdvisory(String type) {
        if (type == null || violationTypesAdvisory == null) {
            return false;
        }
        for (String t : violationTypesAdvisory.split(",")) {
            if (t.trim().equals(type)) {
                return true;
            }
        }
        return false;
    }
}
