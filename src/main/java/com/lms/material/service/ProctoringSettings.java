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

    @Value("${proctoring.frame.max-concurrent:8}")
    private int frameMaxConcurrent = 8;

    @Value("${proctoring.frame.connect-timeout-ms:2000}")
    private int frameConnectTimeoutMs = 2000;

    @Value("${proctoring.frame.read-timeout-ms:8000}")
    private int frameReadTimeoutMs = 8000;
}
