package com.lms.auth.service;

import com.lms.auth.entity.User;
import com.lms.auth.repository.UserRepository;
import com.lms.common.enums.Role;
import com.lms.common.exception.BusinessRuleViolationException;
import com.lms.common.exception.ResourceNotFoundException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.LockedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Xác thực hai bước (TOTP) tùy chọn cho Giảng viên/Quản trị (09/12/2026): bật/tắt, và "thử thách" ở bước đăng nhập thứ hai.
 *
 * <p>Đăng nhập 2 bước: mật khẩu (hoặc Google) đúng nhưng tài khoản đã bật TOTP → {@link #startLoginChallenge} cấp 1 mã
 * tạm ({@code mfaToken}, ngẫu nhiên, sống 5 phút, KHÔNG phải JWT nên không thể dùng làm token truy cập) → người dùng gửi lại
 * mã tạm cùng mã 6 số (hoặc mã khôi phục) tới {@link #completeLoginChallenge}. Sai quá 5 lần thì mã tạm bị hủy; sai quá 10
 * lần/15 phút trên 1 tài khoản thì tạm khóa bước này.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MfaService {

    private static final String CHALLENGE_PREFIX = "mfa_login:";
    private static final String CHALLENGE_TRY_PREFIX = "mfa_login_try:";
    private static final String USER_FAIL_PREFIX = "mfa_fail:";
    private static final String SETUP_PREFIX = "mfa_setup:";
    private static final int MAX_TRIES_PER_CHALLENGE = 5;
    private static final int MAX_FAILS_PER_USER = 10;

    private final UserRepository userRepository;
    private final TotpService totpService;
    private final StringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();

    public record Status(boolean enabled, boolean eligible, int recoveryCodesLeft) {}

    public record Setup(String secret, String otpauthUri) {}

    @Transactional(readOnly = true)
    public Status status(String email) {
        User u = load(email);
        int left = 0;
        if (Boolean.TRUE.equals(u.getTotpEnabled()) && u.getTotpRecoveryHashes() != null && !u.getTotpRecoveryHashes().isBlank()) {
            left = u.getTotpRecoveryHashes().split(",").length;
        }
        return new Status(Boolean.TRUE.equals(u.getTotpEnabled()), eligible(u), left);
    }

    @Transactional(readOnly = true)
    public boolean isEnabled(String email) {
        return userRepository.findByEmail(email).map(u -> Boolean.TRUE.equals(u.getTotpEnabled())).orElse(false);
    }

    /** Bước 1 khi bật: sinh khóa tạm (10 phút), chưa ghi DB cho tới khi người dùng nhập đúng 1 mã từ ứng dụng của họ. */
    public Setup startSetup(String email) {
        User u = load(email);
        requireEligible(u);
        if (Boolean.TRUE.equals(u.getTotpEnabled())) {
            throw new BusinessRuleViolationException("Xác thực hai bước đã được bật cho tài khoản của bạn. Hãy tắt trước nếu muốn thiết lập lại.");
        }
        String secret = totpService.newSecret();
        redis.opsForValue().set(SETUP_PREFIX + u.getId(), secret, Duration.ofMinutes(10));
        return new Setup(secret, totpService.otpauthUri(u.getEmail(), secret));
    }

    /** Bước 2 khi bật: mã đúng thì lưu khóa (mã hóa) và trả 10 mã khôi phục — chỉ hiện bản rõ đúng lần này. */
    @Transactional
    public List<String> enable(String email, String code) {
        User u = load(email);
        requireEligible(u);
        String secret = redis.opsForValue().get(SETUP_PREFIX + u.getId());
        if (secret == null) {
            throw new BusinessRuleViolationException("Phiên thiết lập đã hết hạn. Vui lòng bắt đầu lại để nhận mã QR mới.");
        }
        if (!totpService.verify(u.getId(), secret, code)) {
            throw new BusinessRuleViolationException("Mã xác thực chưa đúng. Vui lòng kiểm tra lại mã 6 số hiện trong ứng dụng xác thực.");
        }
        List<String> recovery = totpService.newRecoveryCodes();
        List<String> hashes = new ArrayList<>();
        for (String c : recovery) hashes.add(totpService.hashRecoveryCode(c));
        u.setTotpSecretEnc(totpService.encrypt(secret));
        u.setTotpRecoveryHashes(String.join(",", hashes));
        u.setTotpEnabled(true);
        u.setTotpEnabledAt(LocalDateTime.now());
        userRepository.save(u);
        redis.delete(SETUP_PREFIX + u.getId());
        log.info("Đã bật xác thực hai bước cho tài khoản id={}", u.getId());
        return recovery;
    }

    /** Tắt cần chứng minh còn giữ thiết bị: mã 6 số hoặc 1 mã khôi phục. */
    @Transactional
    public void disable(String email, String code) {
        User u = load(email);
        if (!Boolean.TRUE.equals(u.getTotpEnabled())) return;
        if (!checkSecondFactor(u, code)) {
            throw new BusinessRuleViolationException("Mã xác thực chưa đúng nên chưa thể tắt xác thực hai bước. Vui lòng nhập mã 6 số hoặc một mã khôi phục.");
        }
        u.setTotpEnabled(false);
        u.setTotpSecretEnc(null);
        u.setTotpRecoveryHashes(null);
        u.setTotpEnabledAt(null);
        userRepository.save(u);
        log.info("Đã tắt xác thực hai bước cho tài khoản id={}", u.getId());
    }

    /** Cấp mã tạm cho bước đăng nhập thứ hai. Chỉ lưu băm SHA-256 của mã tạm trong Redis. */
    public String startLoginChallenge(String email) {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        redis.opsForValue().set(CHALLENGE_PREFIX + sha256(token), email, Duration.ofMinutes(5));
        return token;
    }

    /** Trả email của tài khoản nếu mã tạm còn hạn và mã thứ hai đúng; ngược lại ném lỗi (và đếm sai). */
    @Transactional
    public String completeLoginChallenge(String mfaToken, String code) {
        String key = CHALLENGE_PREFIX + sha256(mfaToken);
        String email = redis.opsForValue().get(key);
        if (email == null) {
            throw new BusinessRuleViolationException("Phiên xác thực đã hết hạn. Vui lòng đăng nhập lại.");
        }
        String failKey = USER_FAIL_PREFIX + email.toLowerCase(java.util.Locale.ROOT);
        String fails = redis.opsForValue().get(failKey);
        if (fails != null && Integer.parseInt(fails) >= MAX_FAILS_PER_USER) {
            throw new LockedException("Có quá nhiều lần nhập mã xác thực chưa đúng. Vui lòng thử lại sau 15 phút.");
        }
        User u = load(email);
        if (checkSecondFactor(u, code)) {
            redis.delete(key);
            redis.delete(CHALLENGE_TRY_PREFIX + sha256(mfaToken));
            redis.delete(failKey);
            return email;
        }
        Long tries = redis.opsForValue().increment(CHALLENGE_TRY_PREFIX + sha256(mfaToken));
        redis.expire(CHALLENGE_TRY_PREFIX + sha256(mfaToken), Duration.ofMinutes(5));
        redis.opsForValue().increment(failKey);
        redis.expire(failKey, Duration.ofMinutes(15));
        if (tries != null && tries >= MAX_TRIES_PER_CHALLENGE) {
            redis.delete(key);
            throw new BusinessRuleViolationException("Bạn đã nhập mã chưa đúng quá nhiều lần. Vui lòng đăng nhập lại để nhận phiên xác thực mới.");
        }
        throw new BusinessRuleViolationException("Mã xác thực chưa đúng. Vui lòng kiểm tra lại mã 6 số trong ứng dụng xác thực hoặc dùng một mã khôi phục.");
    }

    /** Mã 6 số (TOTP) hoặc 1 mã khôi phục chưa dùng — mã khôi phục dùng xong bị gỡ khỏi danh sách. */
    private boolean checkSecondFactor(User u, String code) {
        if (code == null || code.isBlank() || u.getTotpSecretEnc() == null) return false;
        String clean = code.strip();
        if (clean.replace(" ", "").length() == 6 && clean.replace(" ", "").chars().allMatch(Character::isDigit)) {
            return totpService.verify(u.getId(), totpService.decrypt(u.getTotpSecretEnc()), clean);
        }
        String hash = totpService.hashRecoveryCode(clean);
        String stored = u.getTotpRecoveryHashes();
        if (stored == null || stored.isBlank()) return false;
        List<String> list = new ArrayList<>(Arrays.asList(stored.split(",")));
        boolean found = false;
        for (String h : list) {
            // So sánh thời gian cố định, duyệt hết danh sách.
            if (MessageDigest.isEqual(h.getBytes(StandardCharsets.UTF_8), hash.getBytes(StandardCharsets.UTF_8))) found = true;
        }
        if (!found) return false;
        list.remove(hash);
        u.setTotpRecoveryHashes(String.join(",", list));
        userRepository.save(u);
        return true;
    }

    private boolean eligible(User u) {
        return u.getRole() == Role.ADMIN || u.getRole() == Role.INSTRUCTOR;
    }

    private void requireEligible(User u) {
        if (!eligible(u)) {
            throw new BusinessRuleViolationException("Xác thực hai bước hiện dành cho tài khoản Giảng viên và Quản trị viên.");
        }
    }

    private User load(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new ResourceNotFoundException("User", email));
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 không khả dụng");
        }
    }
}
