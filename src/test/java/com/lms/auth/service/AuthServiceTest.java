package com.lms.auth.service;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.lms.auth.dto.AuthResponseDto.TokenRes;
import com.lms.auth.entity.User;
import com.lms.auth.provider.GoogleOAuthProvider;
import com.lms.auth.repository.UserRepository;
import com.lms.auth.security.JwtTokenProvider;
import com.lms.common.enums.Role;
import com.lms.common.exception.BusinessRuleViolationException;
import com.lms.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for AuthService.forgotPassword() - UC04.1
 * Tests OTP generation, storage, and resend rate limiting
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private EmailService emailService;

    @Mock
    private OtpService otpService;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private org.springframework.data.redis.core.SetOperations<String, String> setOperations;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtTokenProvider jwtTokenProvider;

    @Mock
    private GoogleOAuthProvider googleOAuthProvider;

    @Mock
    private LoginAuditService loginAuditService;

    @Mock
    private MfaService mfaService;

    @Mock
    private jakarta.servlet.http.HttpServletRequest request;

    @Mock
    @SuppressWarnings("rawtypes")
    private org.springframework.data.redis.core.HashOperations hashOperations;

    @InjectMocks
    private AuthService authService;

    @Test
    void testGenerateAdminResetLink_GoogleAccount_ShouldRejectAndNotSendEmail() {
        User user = new User();
        user.setEmail("google@lms.local");
        user.setAuthProvider("GOOGLE");
        when(userRepository.findByEmail("google@lms.local")).thenReturn(java.util.Optional.of(user));

        org.junit.jupiter.api.Assertions.assertThrows(
                com.lms.common.exception.BusinessRuleViolationException.class,
                () -> authService.generateAdminResetLink("google@lms.local"));

        verify(emailService, never()).sendPasswordResetLinkEmail(anyString(), anyString(), any());
    }

    @Test
    void testForgotPassword_GoogleAccount_ShouldRejectAndNotSendOtp() {
        User user = new User();
        user.setEmail("google@lms.local");
        user.setAuthProvider("GOOGLE");
        when(userRepository.findByEmail("google@lms.local")).thenReturn(java.util.Optional.of(user));

        assertThrows(com.lms.common.exception.BusinessRuleViolationException.class,
                () -> authService.forgotPassword("google@lms.local"));

        verify(emailService, never()).sendOtpEmail(anyString(), anyString());
    }

    @Test
    void testResetPasswordByToken_GoogleAccount_ShouldRejectAndKeepProvider() {
        User user = new User();
        user.setEmail("google@lms.local");
        user.setAuthProvider("GOOGLE");
        org.springframework.data.redis.core.ValueOperations<String, String> ops =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(ops);
        when(ops.get("pwreset:token:t1")).thenReturn("google@lms.local");
        when(userRepository.findByEmail("google@lms.local")).thenReturn(java.util.Optional.of(user));

        assertThrows(com.lms.common.exception.BusinessRuleViolationException.class,
                () -> authService.resetPasswordByToken("t1", "NewPass123"));

        assertEquals("GOOGLE", user.getAuthProvider());
        verify(userRepository, never()).save(any());
    }

    @Test
    void testForgotPassword_ShouldSendOtpAndStoreInRedis() {
        String email = "student@lms.local";
        String generatedOtp = "123456";

        User user = new User();
        user.setEmail(email);

        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("otp:forgot:resend:" + email)).thenReturn(null);
        when(otpService.generateOtp()).thenReturn(generatedOtp);

        authService.forgotPassword(email);

        // Verify OTP was generated
        verify(otpService, times(1)).generateOtp();

        // Verify OTP was stored in Redis with 5-minute TTL
        verify(valueOperations, times(1)).set("otp:forgot:" + email, generatedOtp, Duration.ofMinutes(5));

        // Verify email was sent with the OTP
        verify(emailService, times(1)).sendOtpEmail(email, generatedOtp);

        // Verify resend count was incremented
        verify(valueOperations, times(1)).increment("otp:forgot:resend:" + email);
        verify(redisTemplate, times(1)).expire("otp:forgot:resend:" + email, Duration.ofHours(1));
    }

    @Test
    void testForgotPassword_ShouldThrowExceptionIfUserNotFound() {
        String email = "nonexistent@lms.local";

        when(userRepository.findByEmail(email)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> {
            authService.forgotPassword(email);
        });

        // Verify email service was never called
        verify(emailService, never()).sendOtpEmail(anyString(), anyString());
    }

    @Test
    void testForgotPassword_ShouldThrowExceptionIfResendLimitExceeded() {
        String email = "student@lms.local";
        String resendKey = "otp:forgot:resend:" + email;

        User user = new User();
        user.setEmail(email);

        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(resendKey)).thenReturn("3");

        assertThrows(BusinessRuleViolationException.class, () -> {
            authService.forgotPassword(email);
        });

        // Verify email service was never called when limit is exceeded
        verify(emailService, never()).sendOtpEmail(anyString(), anyString());
    }

    @Test
    void testForgotPassword_ShouldTrackResendCount() {
        String email = "student@lms.local";
        String generatedOtp = "654321";
        String resendKey = "otp:forgot:resend:" + email;

        User user = new User();
        user.setEmail(email);

        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(resendKey)).thenReturn("1");  // Already sent once
        when(otpService.generateOtp()).thenReturn(generatedOtp);

        authService.forgotPassword(email);

        // Verify resend count was incremented
        verify(valueOperations, times(1)).increment(resendKey);
        // Verify 1-hour TTL was set
        verify(redisTemplate, times(1)).expire(resendKey, Duration.ofHours(1));

        // Verify email was still sent (count is 1, limit is 3)
        verify(emailService, times(1)).sendOtpEmail(email, generatedOtp);
    }

    /**
     * UC04.2 - Reset Password: Verify OTP and reset password
     * Tests OTP validation, password hashing, and token generation
     */
    @Test
    void testResetPassword_ShouldValidateOtpAndResetPassword() {
        String email = "student@lms.local";
        String otp = "123456";
        String newPassword = "NewPassword123!";
        String hashedPassword = "$2a$10$hashedPassword";

        User user = new User();
        user.setEmail(email);
        user.setId(1L);

        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("otp:forgot:" + email)).thenReturn(otp);
        when(passwordEncoder.encode(newPassword)).thenReturn(hashedPassword);
        when(userRepository.save(any(User.class))).thenReturn(user);
        when(jwtTokenProvider.generateAccessToken(any())).thenReturn("access_token");
        when(jwtTokenProvider.generateRefreshToken(any())).thenReturn("refresh_token");
        when(redisTemplate.opsForSet()).thenReturn(setOperations);

        TokenRes tokens = authService.resetPassword(email, otp, newPassword);

        assertNotNull(tokens);
        assertNotNull(tokens.accessToken());
        assertNotNull(tokens.refreshToken());

        // Verify OTP was deleted after successful reset
        verify(redisTemplate, times(1)).delete("otp:forgot:" + email);
        verify(redisTemplate, times(1)).delete("otp:forgot:wrong:" + email);

        // Verify password was encoded and user was saved
        verify(passwordEncoder, times(1)).encode(newPassword);
        verify(userRepository, times(1)).save(any(User.class));
        // Phiên cũ bị thu hồi trước khi cấp phiên mới
        verify(redisTemplate).delete("user_sessions:" + email);
    }

    @Test
    void testResetPassword_ShouldFailOnWrongOtp() {
        String email = "student@lms.local";
        String correctOtp = "123456";
        String wrongOtp = "000000";

        User user = new User();
        user.setEmail(email);

        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("otp:forgot:" + email)).thenReturn(correctOtp);
        when(valueOperations.get("otp:forgot:wrong:" + email)).thenReturn(null);

        assertThrows(BusinessRuleViolationException.class, () ->
            authService.resetPassword(email, wrongOtp, "NewPassword123!")
        );

        // Verify wrong attempts counter was incremented
        verify(valueOperations, times(1)).increment("otp:forgot:wrong:" + email);
        // Verify password was NOT changed
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void testResetPassword_ShouldInvalidateOtpAfter5WrongAttempts() {
        String email = "student@lms.local";
        String correctOtp = "123456";
        String wrongOtp = "000000";

        User user = new User();
        user.setEmail(email);

        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("otp:forgot:" + email)).thenReturn(correctOtp);
        when(valueOperations.get("otp:forgot:wrong:" + email)).thenReturn("4"); // 4 wrong attempts already

        assertThrows(BusinessRuleViolationException.class, () ->
            authService.resetPassword(email, wrongOtp, "NewPassword123!")
        );

        // Verify OTP was deleted due to too many wrong attempts
        verify(redisTemplate, times(1)).delete("otp:forgot:" + email);
        verify(redisTemplate, times(1)).delete("otp:forgot:wrong:" + email);
        // Verify password was NOT changed
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void testResetPassword_ShouldThrowExceptionIfUserNotFound() {
        String email = "nonexistent@lms.local";
        String otp = "123456";
        String newPassword = "NewPassword123!";

        when(userRepository.findByEmail(email)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () ->
            authService.resetPassword(email, otp, newPassword)
        );

        // Verify OTP validation was never attempted
        verify(redisTemplate, never()).opsForValue();
    }

    @Test
    void testResetPassword_ShouldThrowExceptionIfOtpExpired() {
        String email = "student@lms.local";
        String otp = "123456";
        String newPassword = "NewPassword123!";

        User user = new User();
        user.setEmail(email);

        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("otp:forgot:" + email)).thenReturn(null); // OTP expired

        assertThrows(BusinessRuleViolationException.class, () ->
            authService.resetPassword(email, otp, newPassword)
        );

        // Verify password was NOT changed
        verify(userRepository, never()).save(any(User.class));
    }

    /**
     * UC02 extend - Google OAuth2 Login: Create new user if not exists
     * Tests Google token verification, user creation, and JWT generation
     */
    @Test
    void testLoginWithGoogle_ShouldCreateUserIfNotExists() throws GeneralSecurityException, IOException {
        String googleEmail = "user@gmail.com";
        String idToken = "valid-google-token";

        GoogleIdToken.Payload payload = mock(GoogleIdToken.Payload.class);
        when(payload.getEmail()).thenReturn(googleEmail);
        when(payload.getEmailVerified()).thenReturn(true);
        when(payload.get("name")).thenReturn("Google User");
        when(payload.get("picture")).thenReturn("https://example.com/pic.jpg");
        when(googleOAuthProvider.verifyToken(idToken)).thenReturn(payload);

        when(userRepository.findByEmail(googleEmail)).thenReturn(Optional.empty());
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(jwtTokenProvider.generateAccessToken(any())).thenReturn("access_token");
        when(jwtTokenProvider.generateRefreshToken(any())).thenReturn("refresh_token");

        TokenRes tokens = authService.loginWithGoogle(idToken);

        assertNotNull(tokens);
        assertNotNull(tokens.accessToken());
        assertNotNull(tokens.refreshToken());

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(userCaptor.capture());
        User savedUser = userCaptor.getValue();
        assertEquals(googleEmail, savedUser.getEmail());
        assertEquals("Google User", savedUser.getFullName());
        assertEquals("https://example.com/pic.jpg", savedUser.getAvatarUrl());
        assertEquals("GOOGLE", savedUser.getAuthProvider());
        assertEquals(Role.STUDENT, savedUser.getRole());
        assertTrue(savedUser.getIsActive());
        assertNull(savedUser.getPasswordHash());
    }

    /** Tên/ảnh người dùng đã có (kể cả đã tự đổi trong LinguaLearn) KHÔNG bị Google ghi đè ở lần đăng nhập sau. */
    @Test
    void testLoginWithGoogle_ShouldKeepExistingNameAndAvatar() throws GeneralSecurityException, IOException {
        User existingUser = googleLoginWith("Updated Name", "https://example.com/new-pic.jpg", "Old Name", "https://example.com/old-pic.jpg");

        assertEquals("Old Name", existingUser.getFullName());
        assertEquals("https://example.com/old-pic.jpg", existingUser.getAvatarUrl());
        verify(userRepository).save(existingUser);
    }

    /** Tài khoản chưa có tên/ảnh thì lấy từ Google. */
    @Test
    void testLoginWithGoogle_ShouldFillBlankNameAndAvatarFromGoogle() throws GeneralSecurityException, IOException {
        User existingUser = googleLoginWith("Google Name", "https://example.com/google-pic.jpg", "", null);

        assertEquals("Google Name", existingUser.getFullName());
        assertEquals("https://example.com/google-pic.jpg", existingUser.getAvatarUrl());
        verify(userRepository).save(existingUser);
    }

    private User googleLoginWith(String googleName, String googlePicture, String currentName, String currentAvatar)
            throws GeneralSecurityException, IOException {
        String googleEmail = "existing@gmail.com";
        String idToken = "valid-google-token";

        GoogleIdToken.Payload payload = mock(GoogleIdToken.Payload.class);
        when(payload.getEmail()).thenReturn(googleEmail);
        when(payload.getEmailVerified()).thenReturn(true);
        when(payload.get("name")).thenReturn(googleName);
        when(payload.get("picture")).thenReturn(googlePicture);
        when(googleOAuthProvider.verifyToken(idToken)).thenReturn(payload);

        User existingUser = new User();
        existingUser.setEmail(googleEmail);
        existingUser.setFullName(currentName);
        existingUser.setAvatarUrl(currentAvatar);
        when(userRepository.findByEmail(googleEmail)).thenReturn(Optional.of(existingUser));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(jwtTokenProvider.generateAccessToken(any())).thenReturn("access_token");
        when(jwtTokenProvider.generateRefreshToken(any())).thenReturn("refresh_token");

        TokenRes tokens = authService.loginWithGoogle(idToken);

        assertNotNull(tokens);
        assertNotNull(tokens.accessToken());
        return existingUser;
    }

    @Test
    void testLoginWithGoogle_ShouldThrowOnInvalidToken() throws GeneralSecurityException, IOException {
        String invalidToken = "invalid-token";
        when(googleOAuthProvider.verifyToken(invalidToken))
            .thenThrow(new RuntimeException("Invalid Google ID token"));

        assertThrows(RuntimeException.class, () -> authService.loginWithGoogle(invalidToken));

        // Verify no user was created or modified
        verify(userRepository, never()).save(any(User.class));
    }

    /** Tài khoản bị admin khóa không được đăng nhập bằng Google, kể cả khi danh sách khóa trong Redis đã hết hạn. */
    @Test
    void testLoginWithGoogle_ShouldRejectLockedAccount() throws GeneralSecurityException, IOException {
        GoogleIdToken.Payload payload = mock(GoogleIdToken.Payload.class);
        when(payload.getEmail()).thenReturn("locked@gmail.com");
        when(payload.getEmailVerified()).thenReturn(true);
        when(googleOAuthProvider.verifyToken("tok")).thenReturn(payload);
        User locked = new User();
        locked.setEmail("locked@gmail.com");
        locked.setIsActive(false);
        when(userRepository.findByEmail("locked@gmail.com")).thenReturn(Optional.of(locked));

        assertThrows(BusinessRuleViolationException.class, () -> authService.loginWithGoogle("tok"));

        verify(loginAuditService).record(eq("locked@gmail.com"), eq(false), eq("GOOGLE_ACCOUNT_LOCKED"), any(), any());
        verify(userRepository, never()).save(any(User.class));
        verify(jwtTokenProvider, never()).generateAccessToken(any());
    }

    /** Email Google chưa xác minh thì không tìm/liên kết tài khoản theo email. */
    @Test
    void testLoginWithGoogle_ShouldRejectUnverifiedEmail() throws GeneralSecurityException, IOException {
        GoogleIdToken.Payload payload = mock(GoogleIdToken.Payload.class);
        when(payload.getEmail()).thenReturn("victim@company.com");
        when(payload.getEmailVerified()).thenReturn(false);
        when(googleOAuthProvider.verifyToken("tok")).thenReturn(payload);

        assertThrows(BusinessRuleViolationException.class, () -> authService.loginWithGoogle("tok"));

        verify(loginAuditService).record(eq("victim@company.com"), eq(false), eq("GOOGLE_EMAIL_UNVERIFIED"), any(), any());
        verify(userRepository, never()).findByEmail(any());
        verify(userRepository, never()).save(any(User.class));
    }

    /** Đăng nhập Google thành công được ghi vào nhật ký đăng nhập. */
    @Test
    void testLoginWithGoogle_ShouldRecordSuccessInAuditLog() throws GeneralSecurityException, IOException {
        googleLoginWith("Google Name", null, "Old Name", null);

        verify(loginAuditService).record(eq("existing@gmail.com"), eq(true), eq("GOOGLE_OK"), any(), any());
    }

    // ── Refresh token: băm khóa Redis, xoay vòng, phát hiện dùng lại ───────────────

    private User activeUser(String email) {
        User u = new User();
        u.setEmail(email);
        u.setId(5L);
        u.setIsActive(true);
        u.setRole(com.lms.common.enums.Role.STUDENT);
        u.setPasswordHash("x");
        return u;
    }

    @Test
    void refresh_validHashedToken_rotatesAndMarksOldTokenAsRotated() {
        String raw = "old.refresh.token";
        String id = AuthService.tokenId(raw);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(redisTemplate.opsForHash()).thenReturn(hashOperations);
        when(valueOperations.get("refresh_token:" + id)).thenReturn("a@x.com");
        when(jwtTokenProvider.validateToken(raw)).thenReturn(true);
        when(userRepository.findByEmail("a@x.com")).thenReturn(Optional.of(activeUser("a@x.com")));
        when(jwtTokenProvider.generateAccessToken(any())).thenReturn("new-access");
        when(jwtTokenProvider.generateRefreshToken(any())).thenReturn("new-refresh");

        TokenRes res = authService.refreshToken(new com.lms.auth.dto.AuthRequestDto.RefreshTokenReq(raw));

        assertEquals("new-refresh", res.refreshToken());
        verify(redisTemplate).delete("refresh_token:" + id);
        verify(valueOperations).set(eq("refresh_rotated:" + id), startsWith("a@x.com|"), any(java.time.Duration.class));
        // Token mới được lưu theo khóa BĂM, không phải token thô.
        verify(valueOperations).set(eq("refresh_token:" + AuthService.tokenId("new-refresh")), eq("a@x.com"), any(java.time.Duration.class));
        verify(valueOperations, never()).set(eq("refresh_token:new-refresh"), anyString(), any(java.time.Duration.class));
    }

    @Test
    void refresh_legacyRawKeyStillAccepted_soDeployDoesNotLogEveryoneOut() {
        String raw = "legacy.refresh.token";
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(redisTemplate.opsForHash()).thenReturn(hashOperations);
        when(valueOperations.get("refresh_token:" + AuthService.tokenId(raw))).thenReturn(null);
        when(valueOperations.get("refresh_token:" + raw)).thenReturn("a@x.com");
        when(jwtTokenProvider.validateToken(raw)).thenReturn(true);
        when(userRepository.findByEmail("a@x.com")).thenReturn(Optional.of(activeUser("a@x.com")));
        when(jwtTokenProvider.generateAccessToken(any())).thenReturn("new-access");
        when(jwtTokenProvider.generateRefreshToken(any())).thenReturn("new-refresh");

        TokenRes res = authService.refreshToken(new com.lms.auth.dto.AuthRequestDto.RefreshTokenReq(raw));

        assertNotNull(res);
        verify(redisTemplate).delete("refresh_token:" + raw);
    }

    @Test
    void refresh_oldTokenReusedAfterGrace_revokesAllSessionsOfThatUser() {
        String raw = "stolen.refresh.token";
        String id = AuthService.tokenId(raw);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(valueOperations.get(anyString())).thenReturn(null);
        when(valueOperations.get("refresh_rotated:" + id)).thenReturn("a@x.com|" + (System.currentTimeMillis() - 600_000L));
        when(jwtTokenProvider.validateToken(raw)).thenReturn(true);
        when(userRepository.findByEmail("a@x.com")).thenReturn(Optional.empty());

        assertThrows(com.lms.common.exception.BusinessRuleViolationException.class,
                () -> authService.refreshToken(new com.lms.auth.dto.AuthRequestDto.RefreshTokenReq(raw)));

        verify(redisTemplate).delete("user_sessions:a@x.com");
        verify(redisTemplate).delete("user_refresh_tokens:a@x.com");
    }

    @Test
    void refresh_oldTokenReusedWithinGrace_onlyRejects_doesNotRevokeSessions() {
        String raw = "racing.refresh.token";
        String id = AuthService.tokenId(raw);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenReturn(null);
        when(valueOperations.get("refresh_rotated:" + id)).thenReturn("a@x.com|" + (System.currentTimeMillis() - 5_000L));
        when(jwtTokenProvider.validateToken(raw)).thenReturn(true);

        assertThrows(com.lms.common.exception.BusinessRuleViolationException.class,
                () -> authService.refreshToken(new com.lms.auth.dto.AuthRequestDto.RefreshTokenReq(raw)));

        verify(redisTemplate, never()).delete("user_sessions:a@x.com");
    }

    @Test
    void tokenId_isStableSha256Hex_andDiffersFromRawToken() {
        String id = AuthService.tokenId("abc");
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", id);
    }

    @Test
    void loginWithGoogle_mfaEnabled_returnsChallengeAndIssuesNoTokens() throws GeneralSecurityException, IOException {
        GoogleIdToken.Payload payload = mock(GoogleIdToken.Payload.class);
        when(payload.getEmail()).thenReturn("gv@x.com");
        when(payload.getEmailVerified()).thenReturn(true);
        when(googleOAuthProvider.verifyToken("tok")).thenReturn(payload);
        User existing = new User();
        existing.setEmail("gv@x.com");
        existing.setRole(Role.INSTRUCTOR);
        existing.setAuthProvider("GOOGLE");
        when(userRepository.findByEmail("gv@x.com")).thenReturn(Optional.of(existing));
        when(mfaService.isEnabled("gv@x.com")).thenReturn(true);
        when(mfaService.startLoginChallenge("gv@x.com")).thenReturn("challenge-123");

        TokenRes res = authService.loginWithGoogle("tok");

        assertEquals(Boolean.TRUE, res.mfaRequired());
        assertEquals("challenge-123", res.mfaToken());
        assertNull(res.accessToken());
        assertNull(res.refreshToken());
        verify(jwtTokenProvider, never()).generateAccessToken(any());
    }

    @Test
    void verifyMfaLogin_validCode_issuesTokens() {
        lenient().when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        User user = new User();
        user.setEmail("gv@x.com");
        user.setRole(Role.INSTRUCTOR);
        user.setIsActive(true);
        when(mfaService.completeLoginChallenge("c1", "123456")).thenReturn("gv@x.com");
        when(userRepository.findByEmail("gv@x.com")).thenReturn(Optional.of(user));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(jwtTokenProvider.generateAccessToken(any())).thenReturn("access_token");
        when(jwtTokenProvider.generateRefreshToken(any())).thenReturn("refresh_token");

        TokenRes res = authService.verifyMfaLogin(new com.lms.auth.dto.AuthRequestDto.MfaVerifyReq("c1", "123456"));

        assertEquals("access_token", res.accessToken());
        assertNull(res.mfaRequired());
        verify(loginAuditService).record(eq("gv@x.com"), eq(true), eq("MFA_OK"), any(), any());
    }

    @Test
    void verifyMfaLogin_wrongCode_propagatesAndIssuesNothing() {
        lenient().when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        when(mfaService.completeLoginChallenge("c1", "000000"))
                .thenThrow(new BusinessRuleViolationException("Mã xác thực chưa đúng."));

        assertThrows(BusinessRuleViolationException.class,
                () -> authService.verifyMfaLogin(new com.lms.auth.dto.AuthRequestDto.MfaVerifyReq("c1", "000000")));

        verify(jwtTokenProvider, never()).generateAccessToken(any());
        verify(loginAuditService).record(eq("(mfa)"), eq(false), eq("MFA_BAD_CODE"), any(), any());
    }
}
