package com.lms.material.service;

import com.lms.common.config.AiWorkerConfig;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestOperations;
import org.springframework.web.client.RestTemplate;

/**
 * Gọi AI-worker {@code /analyze-frame} (Gemini Vision) cho giám sát thi, có thời gian chờ rõ ràng và giới hạn
 * đồng thời.
 *
 * <p>Dùng {@code RestTemplate} RIÊNG, không dùng bean dùng chung ở {@link AiWorkerConfig}: bean đó không có
 * timeout vì các việc khác (tạo học liệu, lồng tiếng...) chạy rất lâu, đặt timeout 8 giây vào đó sẽ cắt ngang chúng.
 *
 * <p>Fail-open: hết chỗ, quá thời gian hoặc AI-worker lỗi đều trả {@code null} để bỏ qua lượt quét này, không tính là
 * vi phạm của học viên.
 */
@Component
public class ProctoringFrameClient {

    private static final Logger log = LoggerFactory.getLogger(ProctoringFrameClient.class);
    private static final String ANALYZE_PATH = "/api/v1/proctoring/analyze-frame";

    private final RestOperations rest;
    private final String baseUrl;
    private final Semaphore permits;
    private final AtomicLong skippedBusy = new AtomicLong();

    @Autowired
    public ProctoringFrameClient(AiWorkerConfig aiWorkerConfig, ProctoringSettings settings) {
        this(buildRestTemplate(settings), aiWorkerConfig.getBaseUrl(), settings.getFrameMaxConcurrent());
    }

    ProctoringFrameClient(RestOperations rest, String baseUrl, int maxConcurrent) {
        this.rest = rest;
        this.baseUrl = baseUrl;
        this.permits = new Semaphore(Math.max(1, maxConcurrent));
    }

    private static RestTemplate buildRestTemplate(ProctoringSettings settings) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(settings.getFrameConnectTimeoutMs());
        factory.setReadTimeout(settings.getFrameReadTimeoutMs());
        return new RestTemplate(factory);
    }

    /**
     * @return kết quả phân tích, hoặc {@code null} nếu lượt quét bị bỏ qua (hết chỗ / quá thời gian / lỗi).
     */
    @SuppressWarnings("rawtypes")
    public Map analyze(Map<String, Object> payload) {
        if (!permits.tryAcquire()) {
            long skipped = skippedBusy.incrementAndGet();
            log.warn("Bo qua luot quet khung hinh giam sat: het cho dong thoi (tong so luot bi bo qua: {})", skipped);
            return null;
        }
        try {
            return rest.postForObject(baseUrl + ANALYZE_PATH, payload, Map.class);
        } catch (Exception e) {
            log.warn("Phan tich khung hinh giam sat that bai (bo qua luot nay): {}", e.getClass().getSimpleName());
            return null;
        } finally {
            permits.release();
        }
    }
}
