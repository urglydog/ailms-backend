package com.lms.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.*;

import com.lms.auth.entity.User;
import com.lms.auth.repository.UserRepository;
import com.lms.common.enums.Role;
import com.lms.common.exception.BusinessRuleViolationException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.authentication.LockedException;

class MfaServiceTest {

    private UserRepository users;
    private TotpService totp;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> ops;
    private MfaService mfa;
    private User gv;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        // TotpService thật với Redis giả: setIfAbsent trả true (mã chưa dùng).
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        totp = new TotpService(redis, "", "unit-test-jwt-secret-unit-test-jwt-secret");
        mfa = new MfaService(users, totp, redis);
        gv = new User();
        gv.setId(11L);
        gv.setEmail("gv@x.com");
        gv.setRole(Role.INSTRUCTOR);
        when(users.findByEmail("gv@x.com")).thenReturn(Optional.of(gv));
    }

    private String currentCode(String secret) {
        return TotpService.codeFor(TotpService.base32Decode(secret), System.currentTimeMillis() / 1000L / 30L);
    }

    @Test
    void startSetup_studentIsRejected() {
        User sv = new User();
        sv.setEmail("sv@x.com");
        sv.setRole(Role.STUDENT);
        when(users.findByEmail("sv@x.com")).thenReturn(Optional.of(sv));
        assertThrows(BusinessRuleViolationException.class, () -> mfa.startSetup("sv@x.com"));
    }

    @Test
    void enable_withCorrectCode_storesEncryptedSecretAndReturnsTenRecoveryCodes() {
        MfaService.Setup setup = mfa.startSetup("gv@x.com");
        when(ops.get(startsWith("mfa_setup:"))).thenReturn(setup.secret());

        List<String> recovery = mfa.enable("gv@x.com", currentCode(setup.secret()));

        assertEquals(10, recovery.size());
        assertTrue(gv.getTotpEnabled());
        assertNotNull(gv.getTotpSecretEnc());
        assertFalse(gv.getTotpSecretEnc().contains(setup.secret()));
        // DB chỉ giữ băm, không giữ mã khôi phục bản rõ.
        assertFalse(gv.getTotpRecoveryHashes().contains(recovery.get(0)));
        assertEquals(10, gv.getTotpRecoveryHashes().split(",").length);
        verify(users).save(gv);
    }

    @Test
    void enable_withWrongCode_doesNotEnable() {
        MfaService.Setup setup = mfa.startSetup("gv@x.com");
        when(ops.get(startsWith("mfa_setup:"))).thenReturn(setup.secret());
        String wrong = currentCode(setup.secret()).equals("000000") ? "111111" : "000000";

        assertThrows(BusinessRuleViolationException.class, () -> mfa.enable("gv@x.com", wrong));
        assertFalse(Boolean.TRUE.equals(gv.getTotpEnabled()));
        verify(users, never()).save(any());
    }

    private String enableFor(User u) {
        String secret = totp.newSecret();
        u.setTotpEnabled(true);
        u.setTotpSecretEnc(totp.encrypt(secret));
        u.setTotpRecoveryHashes(totp.hashRecoveryCode("AAAAA-BBBBB") + "," + totp.hashRecoveryCode("CCCCC-DDDDD"));
        return secret;
    }

    @Test
    void loginChallenge_correctTotp_returnsEmailAndClearsChallenge() {
        String secret = enableFor(gv);
        String token = mfa.startLoginChallenge("gv@x.com");
        when(ops.get(startsWith("mfa_login:"))).thenReturn("gv@x.com");

        assertEquals("gv@x.com", mfa.completeLoginChallenge(token, currentCode(secret)));
        verify(redis).delete(startsWith("mfa_login:"));
    }

    @Test
    void loginChallenge_recoveryCode_worksOnceThenIsConsumed() {
        enableFor(gv);
        when(ops.get(startsWith("mfa_login:"))).thenReturn("gv@x.com");

        assertEquals("gv@x.com", mfa.completeLoginChallenge("t", "aaaaa-bbbbb"));
        assertEquals(1, gv.getTotpRecoveryHashes().split(",").length);
        // dùng lại chính mã đó → bị từ chối
        assertThrows(BusinessRuleViolationException.class, () -> mfa.completeLoginChallenge("t", "AAAAA-BBBBB"));
    }

    @Test
    void loginChallenge_expiredToken_isRejected() {
        enableFor(gv);
        when(ops.get(startsWith("mfa_login:"))).thenReturn(null);
        assertThrows(BusinessRuleViolationException.class, () -> mfa.completeLoginChallenge("gone", "123456"));
    }

    @Test
    void loginChallenge_fifthWrongCode_destroysChallenge() {
        enableFor(gv);
        when(ops.get(startsWith("mfa_login:"))).thenReturn("gv@x.com");
        when(ops.get(startsWith("mfa_fail:"))).thenReturn(null);
        when(ops.increment(startsWith("mfa_login_try:"))).thenReturn(5L);
        when(ops.increment(startsWith("mfa_fail:"))).thenReturn(5L);

        assertThrows(BusinessRuleViolationException.class, () -> mfa.completeLoginChallenge("t", "000000"));
        verify(redis).delete(startsWith("mfa_login:"));
    }

    @Test
    void loginChallenge_userLockedAfterTooManyFailures() {
        enableFor(gv);
        when(ops.get(startsWith("mfa_login:"))).thenReturn("gv@x.com");
        when(ops.get(startsWith("mfa_fail:"))).thenReturn("10");
        assertThrows(LockedException.class, () -> mfa.completeLoginChallenge("t", "123456"));
    }

    @Test
    void disable_requiresValidCode() {
        String secret = enableFor(gv);
        String wrong = currentCode(secret).equals("000000") ? "111111" : "000000";
        assertThrows(BusinessRuleViolationException.class, () -> mfa.disable("gv@x.com", wrong));
        assertTrue(gv.getTotpEnabled());

        mfa.disable("gv@x.com", currentCode(secret));
        assertFalse(gv.getTotpEnabled());
        assertNull(gv.getTotpSecretEnc());
    }
}
