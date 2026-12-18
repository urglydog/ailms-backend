package com.lms.auth.service;

import com.lms.common.util.SafeErrors;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.lms.auth.dto.AuthRequestDto.*;
import com.lms.auth.dto.AuthResponseDto.*;
import com.lms.auth.entity.User;
import com.lms.auth.provider.GoogleOAuthProvider;
import com.lms.auth.repository.UserRepository;
import com.lms.auth.security.CustomUserDetails;
import com.lms.auth.security.JwtTokenProvider;
import com.lms.common.enums.Role;
import com.lms.common.exception.BusinessRuleViolationException;
import com.lms.common.exception.ConflictException;
import com.lms.common.exception.ResourceNotFoundException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtTokenProvider jwtTokenProvider;
    private final OtpService otpService;
    private final StringRedisTemplate redisTemplate;
    private final EmailService emailService;
    private final GoogleOAuthProvider googleOAuthProvider;
    private final HttpServletRequest request;
    private final ObjectMapper objectMapper;
    private final LoginAuditService loginAuditService;
    private final MfaService mfaService;

    @Value("${google.oauth.mobile-redirect-uri}")
    private String googleMobileRedirectUri;

    @Value("${lms.frontend-base-url:http://localhost:3000}")
    private String frontendBaseUrl;

    /** Scheme app mobile hợp lệ để redirect về sau khi đăng nhập Google — chặn open-redirect, xem app.json "scheme".
     * {@code exp}/{@code exps}: Expo Go (exps là bản HTTPS của tunnel Expo mới, vd {@code exps://c-xxx.on.expo.app/--/...});
     * {@code mobile}: app build thật (scheme khai báo ở app.json). */
    private static final Set<String> ALLOWED_MOBILE_RETURN_SCHEMES = Set.of("exp", "exps", "mobile");

    private static final String LOGIN_FAIL_PREFIX = "login_fail:";
    private static final String REFRESH_TOKEN_PREFIX = "refresh_token:";
    private static final String USER_TOKENS_PREFIX = "user_refresh_tokens:";
    private static final String PENDING_USER_PREFIX = "pending_user:";
    private static final String GOOGLE_MOBILE_CODE_PREFIX = "oauth:google:mobile_code:";
    /** Task 10: Hash {email} -> {refreshToken: JSON{deviceName,ip,lastActiveAt}} — chỉ phục vụ hiển thị danh sách thiết bị, tách biệt khỏi cơ chế xác thực refresh token. */
    private static final String USER_SESSIONS_PREFIX = "user_sessions:";
    /** Dấu vết refresh token đã được xoay vòng: {băm → email|thời điểm}. Dùng lại token đã xoay sau thời gian ân hạn = nghi bị đánh cắp. */
    private static final String ROTATED_REFRESH_PREFIX = "refresh_rotated:";
    private static final long ROTATED_GRACE_MILLIS = 120_000L;
    private static final String LOGIN_FAIL_IP_PREFIX = "login_fail_ip:";
    private static final int MAX_LOGIN_FAILS_PER_IP = 30;

    /**
     * Khóa Redis của refresh token là SHA-256 của token, không phải token thô: ai đọc được Redis (sao lưu, dump, quản trị
     * viên) cũng không lấy được token dùng được. Chuỗi băm một chiều nên chỉ dùng để tra, không khôi phục được.
     */
    static String tokenId(String token) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 không khả dụng", e);
        }
    }

    /**
     * B1 Đăng ký: Lưu tạm thông tin user vào Redis chờ xác thực OTP.
     * Cùng lúc gọi OtpService sinh mã gửi qua mail.
     */
    public void register(RegisterReq req) {
        if (userRepository.findByEmail(req.email()).isPresent()) {
            throw new ConflictException("Email đã được sử dụng");
        }

        // Lưu thông tin đăng ký thô vào Redis (ví dụ: chuỗi nối bằng | )
        String pendingData = req.fullName() + "|" + passwordEncoder.encode(req.password());
        redisTemplate.opsForValue().set(PENDING_USER_PREFIX + req.email(), pendingData, Duration.ofMinutes(10));

        otpService.generateAndSendOtp(req.email());
    }

    /**
     * B2 Đăng ký: Xác nhận OTP và lưu User chính thức vào MySQL
     */
    @Transactional
    public void verifyRegistration(VerifyOtpReq req) {
        otpService.verifyOtp(req.email(), req.otp());

        String pendingData = redisTemplate.opsForValue().get(PENDING_USER_PREFIX + req.email());
        if (pendingData == null) {
            throw new BusinessRuleViolationException("Yêu cầu đăng ký đã hết hạn. Vui lòng đăng ký lại.");
        }

        String[] parts = pendingData.split("\\|");
        
        User user = new User();
        user.setEmail(req.email());
        user.setFullName(parts[0]);
        user.setPasswordHash(parts[1]);
        user.setRole(Role.STUDENT);
        user.setAuthProvider("LOCAL");
        user.setIsActive(true);

        userRepository.save(user);
        redisTemplate.delete(PENDING_USER_PREFIX + req.email());
    }

    /**
     * BR-AUTH-03: Kiểm tra khóa tài khoản và đếm login fail
     * BR-AUTH-04: Sinh và lưu Refresh Token vào Redis
     */
    public TokenRes login(LoginReq req) {
        // Chuẩn hóa email: "A@x.com" và "a@x.com" là cùng một tài khoản nên phải dùng chung bộ đếm sai mật khẩu
        // (trước đây đổi chữ hoa/thường là có thêm 5 lần thử).
        String emailKey = req.email() == null ? "" : req.email().strip().toLowerCase(java.util.Locale.ROOT);
        String failKey = LOGIN_FAIL_PREFIX + emailKey;
        String ip = extractClientIp();
        String ua = request.getHeader("User-Agent");

        // Một IP thử quá nhiều email/mật khẩu khác nhau (dò hàng loạt) cũng bị tạm chặn.
        if (ip != null && !ip.isBlank()) {
            String ipFails = redisTemplate.opsForValue().get(LOGIN_FAIL_IP_PREFIX + ip);
            if (ipFails != null && Integer.parseInt(ipFails) >= MAX_LOGIN_FAILS_PER_IP) {
                loginAuditService.record(emailKey, false, "LOCKED_IP", ip, ua);
                throw new LockedException("Có quá nhiều lần đăng nhập không thành công từ địa chỉ mạng của bạn. Vui lòng thử lại sau 15 phút.");
            }
        }

        String failCountStr = redisTemplate.opsForValue().get(failKey);
        int failCount = failCountStr != null ? Integer.parseInt(failCountStr) : 0;

        if (failCount >= 5) {
            loginAuditService.record(emailKey, false, "LOCKED_EMAIL", ip, ua);
            throw new LockedException("Tài khoản đã bị tạm khóa do nhập sai mật khẩu 5 lần. Vui lòng thử lại sau 15 phút.");
        }

        try {
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(req.email(), req.password())
            );

            // Đăng nhập thành công -> Xóa đếm login fail (BR-AUTH-03)
            redisTemplate.delete(failKey);
            loginAuditService.record(emailKey, true, "OK", ip, ua);

            return issueTokensOrMfaChallenge(authentication);

        } catch (BadCredentialsException ex) {
            // Tăng số lần fail
            Long currentFails = redisTemplate.opsForValue().increment(failKey);
            redisTemplate.expire(failKey, Duration.ofMinutes(15));
            if (ip != null && !ip.isBlank()) {
                redisTemplate.opsForValue().increment(LOGIN_FAIL_IP_PREFIX + ip);
                redisTemplate.expire(LOGIN_FAIL_IP_PREFIX + ip, Duration.ofMinutes(15));
            }
            loginAuditService.record(emailKey, false, "BAD_CREDENTIALS", ip, ua);

            if (currentFails != null && currentFails >= 5) {
                // Có thể tích hợp thêm EmailService gửi cảnh báo tại đây
                throw new LockedException("Bạn đã nhập sai mật khẩu 5 lần. Tài khoản bị tạm khóa 15 phút.");
            }
            throw new BusinessRuleViolationException("Email hoặc mật khẩu không chính xác. Bạn còn " + (5 - currentFails) + " lần thử.");
        }
    }

    /**
     * Cổng chung cho MỌI đường cấp token sau khi đã chứng minh danh tính bằng yếu tố thứ nhất (mật khẩu, Google, OTP đặt lại
     * mật khẩu): tài khoản đã bật xác thực hai bước thì chưa cấp token mà trả mã tạm để người dùng nhập mã 6 số.
     */
    private TokenRes issueTokensOrMfaChallenge(Authentication authentication) {
        CustomUserDetails details = (CustomUserDetails) authentication.getPrincipal();
        if (mfaService.isEnabled(details.getEmail())) {
            return TokenRes.mfaChallenge(mfaService.startLoginChallenge(details.getEmail()));
        }
        return generateTokens(authentication);
    }

    /** Bước đăng nhập thứ hai: mã tạm + mã 6 số (hoặc mã khôi phục) → token thật. */
    public TokenRes verifyMfaLogin(com.lms.auth.dto.AuthRequestDto.MfaVerifyReq req) {
        String ip = extractClientIp();
        String ua = request.getHeader("User-Agent");
        String email;
        try {
            email = mfaService.completeLoginChallenge(req.mfaToken(), req.code());
        } catch (BusinessRuleViolationException | LockedException ex) {
            loginAuditService.record("(mfa)", false, ex instanceof LockedException ? "MFA_LOCKED" : "MFA_BAD_CODE", ip, ua);
            throw ex;
        }
        User user = userRepository.findByEmail(email).orElseThrow(() -> new ResourceNotFoundException("User", email));
        if (Boolean.FALSE.equals(user.getIsActive())) {
            throw new BusinessRuleViolationException("Tài khoản của bạn hiện đang bị khóa. Vui lòng liên hệ bộ phận hỗ trợ.");
        }
        loginAuditService.record(email.toLowerCase(java.util.Locale.ROOT), true, "MFA_OK", ip, ua);
        Authentication authentication = new UsernamePasswordAuthenticationToken(
                new CustomUserDetails(user), null, new CustomUserDetails(user).getAuthorities());
        return generateTokens(authentication);
    }

    private TokenRes generateTokens(Authentication authentication) {
        String accessToken = jwtTokenProvider.generateAccessToken(authentication);
        String refreshToken = jwtTokenProvider.generateRefreshToken(authentication);
        
        CustomUserDetails userDetails = (CustomUserDetails) authentication.getPrincipal();
        
        // Lưu Refresh Token vào Redis với TTL 7 ngày (BR-AUTH-04)
        String tokenId = tokenId(refreshToken);
        redisTemplate.opsForValue().set(REFRESH_TOKEN_PREFIX + tokenId, userDetails.getEmail(), Duration.ofDays(7));
        redisTemplate.opsForSet().add(USER_TOKENS_PREFIX + userDetails.getEmail(), tokenId);
        redisTemplate.expire(USER_TOKENS_PREFIX + userDetails.getEmail(), Duration.ofDays(7));

        recordSessionMeta(userDetails.getEmail(), tokenId);

        return new TokenRes(accessToken, refreshToken);
    }

    /** Task 10: ghi lại thiết bị/IP cho phiên này — best-effort, không được làm hỏng luồng đăng nhập nếu lỗi. */
    private void recordSessionMeta(String email, String tokenId) {
        try {
            String userAgent = request.getHeader("User-Agent");
            String ip = extractClientIp();
            java.util.Map<String, String> meta = new java.util.LinkedHashMap<>();
            meta.put("deviceName", parseDeviceName(userAgent));
            meta.put("ip", ip != null ? ip : "");
            meta.put("lastActiveAt", java.time.LocalDateTime.now().toString());
            redisTemplate.opsForHash().put(USER_SESSIONS_PREFIX + email, tokenId, objectMapper.writeValueAsString(meta));
            redisTemplate.expire(USER_SESSIONS_PREFIX + email, Duration.ofDays(7));
        } catch (Exception e) {
            log.warn("Không thể ghi session metadata cho {}: {}", email, SafeErrors.scrub(e));
        }
    }

    private String extractClientIp() {
        return com.lms.common.ratelimit.RateLimitFilter.clientIp(request);
    }

    /** Suy luận tên thiết bị đơn giản từ User-Agent (không cần thư viện ngoài cho nhu cầu hiển thị cơ bản). */
    private String parseDeviceName(String ua) {
        if (ua == null || ua.isBlank()) return "Thiết bị không xác định";
        String browser = ua.contains("Edg/") ? "Edge"
                : ua.contains("Chrome/") ? "Chrome"
                : ua.contains("Firefox/") ? "Firefox"
                : ua.contains("Safari/") && !ua.contains("Chrome") ? "Safari"
                : "Trình duyệt";
        String os = ua.contains("Windows") ? "Windows"
                : ua.contains("Mac OS") ? "macOS"
                : ua.contains("Android") ? "Android"
                : ua.contains("iPhone") || ua.contains("iPad") ? "iOS"
                : ua.contains("Linux") ? "Linux"
                : "";
        return os.isEmpty() ? browser : browser + " trên " + os;
    }

    public TokenRes refreshToken(RefreshTokenReq req) {
        String tokenId = tokenId(req.refreshToken());
        String email = redisTemplate.opsForValue().get(REFRESH_TOKEN_PREFIX + tokenId);
        boolean legacyRawKey = false;
        if (email == null) {
            // Token cấp trước khi băm khóa Redis (09/12/2026) vẫn còn hiệu lực tối đa 7 ngày: tra thêm khóa cũ để không bắt
            // mọi người đăng nhập lại; token mới cấp từ giờ luôn dùng khóa băm.
            email = redisTemplate.opsForValue().get(REFRESH_TOKEN_PREFIX + req.refreshToken());
            legacyRawKey = email != null;
        }

        if (email == null) {
            detectRefreshTokenReuse(tokenId, req.refreshToken());
            throw new BusinessRuleViolationException("Refresh Token không hợp lệ hoặc đã hết hạn.");
        }
        if (!jwtTokenProvider.validateToken(req.refreshToken())) {
            throw new BusinessRuleViolationException("Refresh Token không hợp lệ hoặc đã hết hạn.");
        }

        // Lấy lại UserDetails để cấp token mới
        final String tokenOwner = email;
        User user = userRepository.findByEmail(tokenOwner)
                .orElseThrow(() -> new ResourceNotFoundException("User", tokenOwner));
                
        if (!user.getIsActive()) {
            throw new LockedException("Tài khoản đã bị khóa.");
        }

        Authentication authentication = new UsernamePasswordAuthenticationToken(
                new CustomUserDetails(user), null, new CustomUserDetails(user).getAuthorities());

        // BUG THẬT (12/10/2026, user báo cáo — "Xem thêm 531 thiết bị") — Xóa token cũ, sinh cặp
        // token mới (Rotation) trước đây CHỈ xoá key `refresh_token:{token}` (value-lookup), KHÔNG
        // xoá token cũ khỏi Set `user_refresh_tokens:{email}` hay Hash `user_sessions:{email}` —
        // mỗi lần FE tự động refresh token ngầm (không phải đăng nhập mới) đều CỘNG THÊM 1 bản ghi
        // "thiết bị" vào danh sách mà không bao giờ dọn bản ghi cũ. Vì `generateTokens()` gọi
        // `.expire()` lại TTL 7 ngày mỗi lần, Set/Hash gần như KHÔNG BAO GIỜ tự hết hạn khi tài
        // khoản còn hoạt động — số "thiết bị" phình vô hạn theo số lần refresh, không phản ánh số
        // thiết bị thật. Giờ dọn cả 2 nơi trước khi sinh token mới, token cũ KHÔNG còn hiện trong
        // danh sách thiết bị nữa sau khi rotate.
        redisTemplate.delete(REFRESH_TOKEN_PREFIX + tokenId);
        redisTemplate.opsForSet().remove(USER_TOKENS_PREFIX + email, tokenId);
        redisTemplate.opsForHash().delete(USER_SESSIONS_PREFIX + email, tokenId);
        if (legacyRawKey) {
            redisTemplate.delete(REFRESH_TOKEN_PREFIX + req.refreshToken());
            redisTemplate.opsForSet().remove(USER_TOKENS_PREFIX + email, req.refreshToken());
            redisTemplate.opsForHash().delete(USER_SESSIONS_PREFIX + email, req.refreshToken());
        }
        // Ghi dấu "token này đã được xoay vòng" để nhận ra việc dùng lại token cũ (xem detectRefreshTokenReuse).
        redisTemplate.opsForValue().set(ROTATED_REFRESH_PREFIX + tokenId, email + "|" + System.currentTimeMillis(), Duration.ofDays(7));
        return generateTokens(authentication);
    }

    /**
     * Refresh token không còn trong Redis nhưng từng được xoay vòng: có 2 khả năng — (1) hai tab/lần gọi chạy đồng thời và
     * lần thứ hai mang token cũ (hợp lệ, xảy ra trong vài giây), hoặc (2) token bị đánh cắp và kẻ lấy cắp dùng lại sau khi
     * chủ thật đã xoay sang token mới. Trong thời gian ân hạn chỉ từ chối; sau đó coi là nghi bị đánh cắp và thu hồi MỌI phiên
     * của tài khoản (buộc đăng nhập lại ở tất cả thiết bị).
     */
    private void detectRefreshTokenReuse(String tokenId, String rawToken) {
        String marker = redisTemplate.opsForValue().get(ROTATED_REFRESH_PREFIX + tokenId);
        if (marker == null || !jwtTokenProvider.validateToken(rawToken)) {
            return;
        }
        int bar = marker.lastIndexOf('|');
        if (bar <= 0) {
            return;
        }
        String owner = marker.substring(0, bar);
        long rotatedAt;
        try {
            rotatedAt = Long.parseLong(marker.substring(bar + 1));
        } catch (NumberFormatException e) {
            return;
        }
        if (System.currentTimeMillis() - rotatedAt > ROTATED_GRACE_MILLIS) {
            log.warn("Phát hiện dùng lại refresh token đã xoay vòng của {} — thu hồi mọi phiên", SafeErrors.maskEmail(owner));
            logoutAllDevices(owner);
            redisTemplate.delete(ROTATED_REFRESH_PREFIX + tokenId);
        }
    }

    public void logout(String refreshToken) {
        String tokenId = tokenId(refreshToken);
        String email = redisTemplate.opsForValue().get(REFRESH_TOKEN_PREFIX + tokenId);
        if (email == null) {
            email = redisTemplate.opsForValue().get(REFRESH_TOKEN_PREFIX + refreshToken); // token cấp trước khi băm khóa
        }
        if (email != null) {
            redisTemplate.opsForSet().remove(USER_TOKENS_PREFIX + email, tokenId, refreshToken);
            redisTemplate.opsForHash().delete(USER_SESSIONS_PREFIX + email, tokenId, refreshToken);
        }
        redisTemplate.delete(REFRESH_TOKEN_PREFIX + tokenId);
        redisTemplate.delete(REFRESH_TOKEN_PREFIX + refreshToken);
    }

    public void logoutAllDevices(String email) {
        java.util.Set<String> tokens = redisTemplate.opsForSet().members(USER_TOKENS_PREFIX + email);
        if (tokens != null && !tokens.isEmpty()) {
            for (String token : tokens) {
                redisTemplate.delete(REFRESH_TOKEN_PREFIX + token);
            }
        }
        redisTemplate.delete(USER_TOKENS_PREFIX + email);
        redisTemplate.delete(USER_SESSIONS_PREFIX + email);
        // Xoá cả phiên xem video hiện tại (nếu có) — key "user_stream:" dùng userId (Long), không
        // phải email (PlayerHeartbeatService), nên phải tra User trước.
        userRepository.findByEmail(email).ifPresent(user ->
                redisTemplate.delete("user_stream:" + user.getId()));
    }

    /** Task 10: liệt kê các thiết bị/phiên đang đăng nhập (dựa trên refresh token còn hiệu lực). */
    public java.util.List<java.util.Map<String, String>> getActiveSessions(String email) {
        java.util.Map<Object, Object> entries = redisTemplate.opsForHash().entries(USER_SESSIONS_PREFIX + email);
        java.util.List<java.util.Map<String, String>> result = new java.util.ArrayList<>();
        for (Object value : entries.values()) {
            try {
                @SuppressWarnings("unchecked")
                java.util.Map<String, String> meta = objectMapper.readValue((String) value, java.util.Map.class);
                result.add(meta);
            } catch (Exception e) {
                log.warn("Bỏ qua session metadata hỏng cho {}: {}", email, SafeErrors.scrub(e));
            }
        }
        result.sort((a, b) -> b.getOrDefault("lastActiveAt", "").compareTo(a.getOrDefault("lastActiveAt", "")));
        return result;
    }

    /**
     * UC04.1 - Gửi OTP để đặt lại mật khẩu
     * BR-AUTH-02: OTP 5 phút hiệu lực, gửi lại <= 3 lần/email/giờ, lưu Redis
     */
    public void forgotPassword(String email) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User", email));
        rejectIfGoogleAccount(user);

        String otp = generateOtp();
        String redisKey = "otp:forgot:" + email;
        redisTemplate.opsForValue().set(redisKey, otp, Duration.ofMinutes(5));

        // Track resend count: otp:forgot:resend:{email} with 1-hour TTL (max 3 resends)
        String resendKey = "otp:forgot:resend:" + email;
        String resendCountStr = redisTemplate.opsForValue().get(resendKey);
        Integer resendCount = resendCountStr != null ? Integer.parseInt(resendCountStr) : 0;

        if (resendCount >= 3) {
            throw new BusinessRuleViolationException("Đã vượt quá số lần gửi OTP cho email này trong 1 giờ");
        }

        redisTemplate.opsForValue().increment(resendKey);
        redisTemplate.expire(resendKey, Duration.ofHours(1));

        emailService.sendOtpEmail(email, otp);
        log.info("OTP đã được gửi đến email: {}", email);
    }

    /**
     * UC04.2 - Verify OTP and reset password
     * BR-AUTH-02: OTP max 5 wrong attempts, then invalidated
     * BR-AUTH-01: Hash password with Bcrypt cost >= 10
     * Auto-login user after successful reset (return JWT tokens)
     */
    @Transactional
    public TokenRes resetPassword(String email, String otp, String newPassword) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User", email));
        rejectIfGoogleAccount(user);

        String redisKey = "otp:forgot:" + email;
        String storedOtp = redisTemplate.opsForValue().get(redisKey);

        if (storedOtp == null) {
            throw new BusinessRuleViolationException("OTP đã hết hạn hoặc không tồn tại");
        }

        if (!storedOtp.equals(otp)) {
            // Track wrong attempts
            String wrongKey = "otp:forgot:wrong:" + email;
            String wrongCountStr = redisTemplate.opsForValue().get(wrongKey);
            Integer wrongCount = wrongCountStr != null ? Integer.parseInt(wrongCountStr) : 0;

            if (wrongCount >= 4) {
                // 5th wrong attempt - invalidate OTP
                redisTemplate.delete(redisKey);
                redisTemplate.delete(wrongKey);
                throw new BusinessRuleViolationException("Sai OTP quá 5 lần. Vui lòng yêu cầu gửi lại.");
            }

            // Increment wrong attempt counter
            redisTemplate.opsForValue().increment(wrongKey);
            redisTemplate.expire(wrongKey, Duration.ofMinutes(5));
            throw new BusinessRuleViolationException("OTP không chính xác");
        }

        // OTP correct, reset password
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setAuthProvider("LOCAL");
        userRepository.save(user);

        // Cleanup Redis
        redisTemplate.delete(redisKey);
        redisTemplate.delete("otp:forgot:wrong:" + email);

        // Đặt lại mật khẩu thì mọi phiên cũ phải hết hiệu lực (gọi TRƯỚC khi cấp token mới bên dưới).
        logoutAllDevices(email);

        // Auto-login user and return tokens
        Authentication authentication = new UsernamePasswordAuthenticationToken(
                new CustomUserDetails(user), null, new CustomUserDetails(user).getAuthorities());

        return issueTokensOrMfaChallenge(authentication);
    }

    /** Tài khoản Google không có mật khẩu (BR-AUTH-01) — mọi luồng đặt lại mật khẩu (OTP, link Admin)
     * đều phải chặn, nếu không {@code setAuthProvider("LOCAL")} sẽ biến tài khoản Google thành LOCAL (05/11/2026). */
    private void rejectIfGoogleAccount(User user) {
        if ("GOOGLE".equals(user.getAuthProvider())) {
            throw new BusinessRuleViolationException(
                    "Tài khoản này đăng nhập bằng Google, không có mật khẩu để đặt lại. Vui lòng dùng nút Đăng nhập bằng Google.");
        }
    }

    /**
     * Admin hỗ trợ user khi quên-mật-khẩu-nhưng-email/OTP không tới được (23/10/2026) — khác
     * hẳn {@link #forgotPassword}: sinh 1 token ngẫu nhiên thay vì OTP. Từ 05/11/2026 link được
     * tự động gửi qua email cho user; link vẫn trả về cho Admin làm dự phòng (mail lỗi/vào spam).
     * TTL 30 phút.
     */
    public ResetLinkRes generateAdminResetLink(String email) {
        User target = userRepository.findByEmail(email).orElseThrow(() -> new ResourceNotFoundException("User", email));
        rejectIfGoogleAccount(target);

        String token = UUID.randomUUID().toString();
        String redisKey = "pwreset:token:" + token;
        Duration ttl = Duration.ofMinutes(30);
        redisTemplate.opsForValue().set(redisKey, email, ttl);

        String resetLink = frontendBaseUrl + "/reset-password?token=" + token;
        java.time.LocalDateTime expiresAt = java.time.LocalDateTime.now().plus(ttl);
        // Best-effort (05/11/2026): lỗi gửi mail không throw — Admin vẫn thấy link ở UI làm dự phòng.
        emailService.sendPasswordResetLinkEmail(email, resetLink, expiresAt);

        return new ResetLinkRes(resetLink, expiresAt);
    }

    /** Consume token sinh bởi {@link #generateAdminResetLink} — không auto-login, user tự đăng nhập lại. */
    @Transactional
    public void resetPasswordByToken(String token, String newPassword) {
        String redisKey = "pwreset:token:" + token;
        String email = redisTemplate.opsForValue().get(redisKey);
        if (email == null) {
            throw new BusinessRuleViolationException("Link đặt lại mật khẩu đã hết hạn hoặc không hợp lệ");
        }
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User", email));
        // Chặn cả lúc consume: token sinh trước khi có guard ở generateAdminResetLink vẫn không đổi được tài khoản Google.
        rejectIfGoogleAccount(user);

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setAuthProvider("LOCAL");
        userRepository.save(user);
        redisTemplate.delete(redisKey);
        logoutAllDevices(email);
    }

    /**
     * UC02 extend - Google OAuth2 Login
     * BR-AUTH-01: Create/update user from Google OAuth2 token
     * BR-AUTH-04: Sinh và lưu Refresh Token vào Redis
     *
     * @param idToken Google ID token from frontend
     * @return TokenRes containing access and refresh tokens
     * @throws GeneralSecurityException if token verification fails
     * @throws IOException if token verification fails
     */
    @Transactional
    public TokenRes loginWithGoogle(String idToken) throws GeneralSecurityException, IOException {
        GoogleIdToken.Payload payload = googleOAuthProvider.verifyToken(idToken);
        String ip = extractClientIp();
        String ua = request.getHeader("User-Agent");

        String email = payload.getEmail();
        String emailKey = email == null ? "" : email.toLowerCase(java.util.Locale.ROOT);
        // Chỉ tin email Google đã xác minh: tài khoản được tìm/liên kết theo email, nên email chưa xác minh có thể chiếm
        // tài khoản LinguaLearn sẵn có cùng địa chỉ.
        if (email == null || !Boolean.TRUE.equals(payload.getEmailVerified())) {
            loginAuditService.record(emailKey, false, "GOOGLE_EMAIL_UNVERIFIED", ip, ua);
            throw new BusinessRuleViolationException("Email của tài khoản Google này chưa được xác minh. Vui lòng xác minh email với Google rồi đăng nhập lại.");
        }
        Optional<User> existingUser = userRepository.findByEmail(email);

        User user;
        if (existingUser.isPresent()) {
            user = existingUser.get();
            // Tài khoản bị khóa không được đăng nhập bằng Google — giống đăng nhập mật khẩu và bước xác thực hai lớp.
            // Trước đây chỉ có danh sách khóa trong Redis (hết hạn sau 7 ngày) chặn token, nên sau 7 ngày tài khoản bị khóa vẫn vào được.
            if (Boolean.FALSE.equals(user.getIsActive())) {
                loginAuditService.record(emailKey, false, "GOOGLE_ACCOUNT_LOCKED", ip, ua);
                throw new BusinessRuleViolationException("Tài khoản của bạn hiện đang bị khóa. Vui lòng liên hệ bộ phận hỗ trợ.");
            }
            // Chỉ lấy tên/ảnh từ Google khi tài khoản CHƯA có — trước đây mỗi lần đăng nhập Google đều ghi đè, nên tên/ảnh người dùng
            // tự đổi trong LinguaLearn bị mất ở lần đăng nhập kế tiếp.
            if (payload.get("name") != null && (user.getFullName() == null || user.getFullName().isBlank())) {
                user.setFullName((String) payload.get("name"));
            }
            if (payload.get("picture") != null && (user.getAvatarUrl() == null || user.getAvatarUrl().isBlank())) {
                user.setAvatarUrl((String) payload.get("picture"));
            }
            log.info("Updated existing Google OAuth user: {}", email);
        } else {
            // Create new user from Google OAuth
            user = new User();
            user.setEmail(email);
            user.setFullName((String) payload.get("name"));
            user.setAvatarUrl((String) payload.get("picture"));
            user.setAuthProvider("GOOGLE");
            user.setRole(Role.STUDENT);
            user.setIsActive(true);
            user.setPasswordHash(null);  // No password for Google OAuth users (BR-AUTH-01)
            log.info("Created new Google OAuth user: {}", email);
        }

        userRepository.save(user);
        loginAuditService.record(emailKey, true, "GOOGLE_OK", ip, ua);

        // Create authentication and generate tokens
        Authentication authentication = new UsernamePasswordAuthenticationToken(
                new CustomUserDetails(user), null, new CustomUserDetails(user).getAuthorities());

        return issueTokensOrMfaChallenge(authentication);
    }

    /**
     * Luồng mobile (Expo Go không mở được custom URL scheme nên không thể nhận id_token trực
     * tiếp như web) — BE đứng giữa nhận redirect từ Google (`code` qua HTTPS), tự đổi lấy
     * id_token bằng client secret (app không bao giờ cầm secret), rồi tái dùng {@link #loginWithGoogle}
     * y hệt luồng web. Thay vì nhét thẳng JWT vào URL redirect (lộ qua lịch sử trình duyệt/log),
     * sinh 1 mã dùng-1-lần ngắn hạn để app đổi lấy JWT thật ở bước sau ({@link #exchangeGoogleMobileCode}).
     *
     * @param code authorization code Google trả về
     * @param state do app sinh ra lúc mở trình duyệt — ở đây chỉ chứa URL redirect về app (urlencoded),
     *              KHÔNG phải CSRF token thật vì bước này chưa có session nào để đối chiếu; vẫn an toàn vì
     *              scheme bị chặn whitelist nên không thể lợi dụng làm open-redirect ra ngoài app.
     * @return URL đầy đủ để 302 redirect về app (kèm mã dùng-1-lần), vd {@code exp://.../--/google-auth-return?code=...}
     */
    @Transactional
    public String handleGoogleMobileCallback(String code, String state) throws GeneralSecurityException, IOException {
        String appReturnUrl = state != null ? URLDecoder.decode(state, StandardCharsets.UTF_8) : null;
        if (appReturnUrl == null || appReturnUrl.isBlank()) {
            throw new BusinessRuleViolationException("Thiếu thông tin redirect về app (state).");
        }

        URI appReturnUri = URI.create(appReturnUrl);
        String scheme = appReturnUri.getScheme();
        boolean isAllowedAppScheme = scheme != null && ALLOWED_MOBILE_RETURN_SCHEMES.contains(scheme.toLowerCase());
        // http(s)://localhost | 127.0.0.1 — CHỈ để test nhanh bằng `expo start --web` lúc dev,
        // không dùng lúc demo/production (Expo Go thật luôn trả về scheme exp://). Giới hạn
        // đúng host loopback nên không thể lợi dụng làm open-redirect ra domain ngoài.
        boolean isLocalWebDev = scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                && appReturnUri.getHost() != null
                && (appReturnUri.getHost().equalsIgnoreCase("localhost") || appReturnUri.getHost().equals("127.0.0.1"));
        if (!isAllowedAppScheme && !isLocalWebDev) {
            throw new BusinessRuleViolationException("Redirect scheme không hợp lệ.");
        }

        String idToken = googleOAuthProvider.exchangeCodeForIdToken(code, googleMobileRedirectUri);
        TokenRes tokens = loginWithGoogle(idToken);

        String exchangeCode = UUID.randomUUID().toString();
        try {
            redisTemplate.opsForValue().set(
                    GOOGLE_MOBILE_CODE_PREFIX + exchangeCode,
                    objectMapper.writeValueAsString(tokens),
                    Duration.ofMinutes(2));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new RuntimeException(e);
        }

        String separator = appReturnUrl.contains("?") ? "&" : "?";
        return appReturnUrl + separator + "code=" + exchangeCode;
    }

    /** Đổi mã dùng-1-lần (sinh ở {@link #handleGoogleMobileCallback}) lấy JWT thật — xoá ngay sau khi đọc. */
    public TokenRes exchangeGoogleMobileCode(String code) {
        String key = GOOGLE_MOBILE_CODE_PREFIX + code;
        String json = redisTemplate.opsForValue().get(key);
        if (json == null) {
            throw new BusinessRuleViolationException("Mã xác thực đã hết hạn hoặc không hợp lệ.");
        }
        redisTemplate.delete(key);

        try {
            return objectMapper.readValue(json, TokenRes.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Generate a random 6-digit OTP
     */
    private String generateOtp() {
        return otpService.generateOtp();
    }
}
