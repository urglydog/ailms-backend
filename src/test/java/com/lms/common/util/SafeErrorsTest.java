package com.lms.common.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClientException;

/** Lỗi gọi HTTP chứa nguyên URL (kể cả ?key=...) — không được để lọt ra log hay ra người dùng. */
class SafeErrorsTest {

    // Khóa giả dựng lúc chạy bằng cách nối chuỗi, để quét bí mật trên mã nguồn không nhận nhầm thành khóa thật.
    private static final String FAKE_GOOGLE = "AI" + "za" + "SyFAKEFAKEFAKEFAKEFAKEFAKE12345";

    @Test
    void scrub_hidesKeyInQueryString() {
        RestClientException e = new RestClientException(
                "I/O error on GET request for \"https://www.googleapis.com/youtube/v3/videos?part=x&key=" + FAKE_GOOGLE + "&id=abc\"");
        String out = SafeErrors.scrub(e);
        assertThat(out).doesNotContain(FAKE_GOOGLE).contains("<redacted>").contains("RestClientException");
    }

    @Test
    void scrub_hidesBearerAndBareGoogleKey() {
        String out = SafeErrors.redact("Authorization: Bearer abcdefghijklmnop1234 và khóa " + FAKE_GOOGLE);
        assertThat(out).doesNotContain("abcdefghijklmnop1234").doesNotContain(FAKE_GOOGLE);
    }

    @Test
    void scrub_truncatesLongMessages() {
        assertThat(SafeErrors.scrub(new RuntimeException("x".repeat(5000))).length()).isLessThan(400);
    }

    @Test
    void forClient_neverEchoesOriginalMessage() {
        String out = SafeErrors.forClient(new RuntimeException("url có ?key=" + FAKE_GOOGLE));
        assertThat(out).doesNotContain(FAKE_GOOGLE).doesNotContain("key=");
    }

    @Test
    void maskEmail_keepsDomainOnly() {
        assertThat(SafeErrors.maskEmail("nguyenvana@gmail.com")).isEqualTo("ng***@gmail.com");
        assertThat(SafeErrors.maskEmail(null)).isEqualTo("null");
    }
}
