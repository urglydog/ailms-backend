package com.lms.material.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestOperations;

/** Lời gọi analyze-frame phải fail-open: hết chỗ, quá thời gian, lỗi đều trả null và luôn trả lại chỗ đã giữ. */
@ExtendWith(MockitoExtension.class)
class ProctoringFrameClientTest {

    private static final String URL = "http://ai-api:8000/api/v1/proctoring/analyze-frame";

    @Mock private RestOperations rest;

    private Map<String, Object> payload() {
        Map<String, Object> p = new HashMap<>();
        p.put("image_base64", "AAAA");
        p.put("mime_type", "image/jpeg");
        return p;
    }

    @Test
    void thanhCong_traKetQuaCuaAiWorker() {
        Map<String, Object> body = new HashMap<>();
        body.put("person_count", 1);
        when(rest.postForObject(eq(URL), any(), eq(Map.class))).thenReturn(body);
        ProctoringFrameClient client = new ProctoringFrameClient(rest, "http://ai-api:8000", 2);

        assertThat(client.analyze(payload())).isSameAs(body);
    }

    @Test
    void quaThoiGian_traNull_vaVanGiaiPhongCho() {
        when(rest.postForObject(eq(URL), any(), eq(Map.class)))
                .thenThrow(new ResourceAccessException("Read timed out"))
                .thenReturn(new HashMap<String, Object>());
        // Chỉ 1 chỗ: nếu lần lỗi không trả chỗ thì lần 2 sẽ bị coi là "hết chỗ" và trả null.
        ProctoringFrameClient client = new ProctoringFrameClient(rest, "http://ai-api:8000", 1);

        assertThat(client.analyze(payload())).isNull();
        assertThat(client.analyze(payload())).isNotNull();
        verify(rest, times(2)).postForObject(eq(URL), any(), eq(Map.class));
    }

    @Test
    void hetCho_boQuaLuotQuet_khongGoiAiWorker() throws Exception {
        CountDownLatch inCall = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(rest.postForObject(eq(URL), any(), eq(Map.class))).thenAnswer(inv -> {
            inCall.countDown();
            release.await(5, TimeUnit.SECONDS);
            return new HashMap<String, Object>();
        });
        ProctoringFrameClient client = new ProctoringFrameClient(rest, "http://ai-api:8000", 1);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Map> first = pool.submit(() -> client.analyze(payload()));
            assertThat(inCall.await(5, TimeUnit.SECONDS)).isTrue();

            // Chỗ duy nhất đang bị giữ → lượt thứ hai bị bỏ qua ngay, không chờ, không gọi AI-worker.
            assertThat(client.analyze(payload())).isNull();
            verify(rest, times(1)).postForObject(eq(URL), any(), eq(Map.class));

            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isNotNull();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
}
