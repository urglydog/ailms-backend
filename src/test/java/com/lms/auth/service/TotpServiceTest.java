package com.lms.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class TotpServiceTest {

    private StringRedisTemplate redis;
    private ValueOperations<String, String> ops;
    private TotpService totp;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        lenient().when(redis.opsForValue()).thenReturn(ops);
        totp = new TotpService(redis, "", "unit-test-jwt-secret-unit-test-jwt-secret");
    }

    /** Vector kiểm thử RFC 6238 (khóa ASCII "12345678901234567890", SHA-1), lấy 6 chữ số cuối của mã 8 số. */
    @Test
    void codeFor_matchesRfc6238Vectors() {
        byte[] key = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        assertEquals("287082", TotpService.codeFor(key, 59L / 30));
        assertEquals("081804", TotpService.codeFor(key, 1111111109L / 30));
        assertEquals("050471", TotpService.codeFor(key, 1111111111L / 30));
        assertEquals("005924", TotpService.codeFor(key, 1234567890L / 30));
        assertEquals("279037", TotpService.codeFor(key, 2000000000L / 30));
    }

    @Test
    void base32_roundTrip() {
        byte[] raw = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        String enc = TotpService.base32Encode(raw);
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", enc);
        assertArrayEquals(raw, TotpService.base32Decode(enc));
    }

    @Test
    void verify_acceptsCurrentAndAdjacentStep_rejectsFarStep() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        String secret = TotpService.base32Encode("12345678901234567890".getBytes(StandardCharsets.US_ASCII));
        assertTrue(totp.verifyAt(1L, secret, "287082", 59L));         // đúng bước
        assertTrue(totp.verifyAt(1L, secret, "287082", 59L + 30L));   // lệch +1 bước vẫn nhận
        assertFalse(totp.verifyAt(1L, secret, "287082", 59L + 120L)); // lệch 4 bước thì không
        assertFalse(totp.verifyAt(1L, secret, "12345", 59L));         // sai độ dài
        assertFalse(totp.verifyAt(1L, secret, "abcdef", 59L));        // không phải số
    }

    @Test
    void verify_sameStepTwice_isRejectedAsReplay() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true, false);
        String secret = TotpService.base32Encode("12345678901234567890".getBytes(StandardCharsets.US_ASCII));
        assertTrue(totp.verifyAt(7L, secret, "287082", 59L));
        assertFalse(totp.verifyAt(7L, secret, "287082", 59L));
    }

    @Test
    void encryptDecrypt_roundTrip_andDifferentIvEachTime() {
        String a = totp.encrypt("JBSWY3DPEHPK3PXP");
        String b = totp.encrypt("JBSWY3DPEHPK3PXP");
        assertNotEquals(a, b);
        assertTrue(a.startsWith("v1:"));
        assertFalse(a.contains("JBSWY3DPEHPK3PXP"));
        assertEquals("JBSWY3DPEHPK3PXP", totp.decrypt(a));
    }

    @Test
    void decrypt_withDifferentKey_fails() {
        String enc = totp.encrypt("JBSWY3DPEHPK3PXP");
        TotpService other = new TotpService(redis, "", "another-secret-another-secret-another");
        assertThrows(com.lms.common.exception.BusinessRuleViolationException.class, () -> other.decrypt(enc));
    }

    @Test
    void recoveryCodes_areTenUnique_andHashIgnoresCaseAndDash() {
        var codes = totp.newRecoveryCodes();
        assertEquals(10, codes.size());
        assertEquals(10, new java.util.HashSet<>(codes).size());
        String c = codes.get(0);
        assertTrue(c.matches("[A-Z2-9]{5}-[A-Z2-9]{5}"));
        assertEquals(totp.hashRecoveryCode(c), totp.hashRecoveryCode(c.replace("-", "").toLowerCase()));
    }

    @Test
    void otpauthUri_containsIssuerAndEncodedLabel() {
        String uri = totp.otpauthUri("gv@x.com", "ABC234");
        assertTrue(uri.startsWith("otpauth://totp/LinguaLearn%3Agv%40x.com?secret=ABC234"));
        assertTrue(uri.contains("issuer=LinguaLearn"));
    }
}
