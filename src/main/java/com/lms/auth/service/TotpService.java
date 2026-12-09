package com.lms.auth.service;

import com.lms.common.exception.BusinessRuleViolationException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Các phép tính thuần cho xác thực hai bước TOTP (RFC 6238, HMAC-SHA1, 6 chữ số, chu kỳ 30 giây — tương thích Google
 * Authenticator/Authy/1Password). Không biết gì về người dùng hay luồng đăng nhập: việc đó thuộc {@link MfaService}.
 *
 * <p>Khóa TOTP lưu trong DB dạng mã hóa AES-256-GCM ({@code v1:base64(iv||ct+tag)}). Khóa mã hóa lấy từ
 * {@code lms.security.totp-encryption-key} nếu có, nếu không thì dẫn xuất từ {@code lms.jwt.secret} (HMAC-SHA256 với nhãn
 * riêng) — vì vậy ĐỔI jwt secret mà chưa đặt khóa riêng sẽ làm các khóa TOTP đã lưu không giải mã được.
 */
@Service
public class TotpService {

    private static final int DIGITS = 6;
    private static final long PERIOD_SECONDS = 30L;
    /** Chấp nhận mã của bước trước/sau 1 chu kỳ để chịu lệch đồng hồ điện thoại. */
    private static final int WINDOW = 1;
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    /** Bảng mã khôi phục bỏ các ký tự dễ nhầm (0/O, 1/I). */
    private static final String RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final String ISSUER = "LinguaLearn";
    private static final String CIPHER_PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final StringRedisTemplate redis;
    private final byte[] aesKey;
    private final SecureRandom random = new SecureRandom();

    public TotpService(StringRedisTemplate redis,
                       @Value("${lms.security.totp-encryption-key:}") String dedicatedKey,
                       @Value("${lms.jwt.secret}") String jwtSecret) {
        this.redis = redis;
        String material = (dedicatedKey != null && !dedicatedKey.isBlank()) ? dedicatedKey : jwtSecret;
        this.aesKey = hmacSha256(material.getBytes(StandardCharsets.UTF_8), "totp-secret-v1".getBytes(StandardCharsets.UTF_8));
    }

    /** Khóa TOTP mới: 20 byte ngẫu nhiên, mã hóa Base32 (không đệm) — đúng định dạng ứng dụng xác thực đọc được. */
    public String newSecret() {
        byte[] raw = new byte[20];
        random.nextBytes(raw);
        return base32Encode(raw);
    }

    public String otpauthUri(String email, String secret) {
        String label = URLEncoder.encode(ISSUER + ":" + email, StandardCharsets.UTF_8).replace("+", "%20");
        return "otpauth://totp/" + label + "?secret=" + secret + "&issuer=" + URLEncoder.encode(ISSUER, StandardCharsets.UTF_8)
                + "&algorithm=SHA1&digits=" + DIGITS + "&period=" + PERIOD_SECONDS;
    }

    /**
     * Kiểm mã 6 số. Mỗi mã chỉ được dùng 1 lần cho mỗi người dùng (chống kẻ nhìn trộm/ghi lại dùng lại mã còn hạn trong
     * 30–90 giây): bước thời gian đã khớp được ghi vào Redis, lần sau khớp lại bước đó bị từ chối.
     */
    public boolean verify(long userId, String secret, String code) {
        return verifyAt(userId, secret, code, System.currentTimeMillis() / 1000L);
    }

    boolean verifyAt(long userId, String secret, String code, long epochSeconds) {
        if (code == null || secret == null) return false;
        String clean = code.strip().replace(" ", "");
        if (clean.length() != DIGITS || !clean.chars().allMatch(Character::isDigit)) return false;
        byte[] key = base32Decode(secret);
        long counter = epochSeconds / PERIOD_SECONDS;
        long matched = -1;
        // Duyệt hết cửa sổ (không thoát sớm) để thời gian xử lý không tiết lộ mã đúng ở bước nào.
        for (int i = -WINDOW; i <= WINDOW; i++) {
            String expected = codeFor(key, counter + i);
            if (MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), clean.getBytes(StandardCharsets.UTF_8))) {
                matched = counter + i;
            }
        }
        if (matched < 0) return false;
        Boolean fresh = redis.opsForValue().setIfAbsent("totp_used:" + userId + ":" + matched, "1", Duration.ofMinutes(3));
        return Boolean.TRUE.equals(fresh);
    }

    /** Mã TOTP của 1 bước thời gian (RFC 4226 dynamic truncation). Để package-private cho test. */
    static String codeFor(byte[] key, long counter) {
        byte[] msg = new byte[8];
        long c = counter;
        for (int i = 7; i >= 0; i--) {
            msg[i] = (byte) (c & 0xff);
            c >>= 8;
        }
        byte[] h;
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            h = mac.doFinal(msg);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 không khả dụng");
        }
        int offset = h[h.length - 1] & 0x0f;
        int bin = ((h[offset] & 0x7f) << 24) | ((h[offset + 1] & 0xff) << 16) | ((h[offset + 2] & 0xff) << 8) | (h[offset + 3] & 0xff);
        int otp = bin % 1_000_000;
        return String.format("%0" + DIGITS + "d", otp);
    }

    /** 10 mã khôi phục dạng XXXXX-XXXXX, dùng khi mất điện thoại; chỉ hiện bản rõ đúng 1 lần lúc bật. */
    public List<String> newRecoveryCodes() {
        List<String> codes = new ArrayList<>();
        for (int n = 0; n < 10; n++) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 10; i++) {
                if (i == 5) sb.append('-');
                sb.append(RECOVERY_ALPHABET.charAt(random.nextInt(RECOVERY_ALPHABET.length())));
            }
            codes.add(sb.toString());
        }
        return codes;
    }

    /** Chuẩn hóa (bỏ gạch/khoảng trắng, chữ hoa) rồi băm SHA-256 — người dùng gõ hoa/thường, có/không gạch đều khớp. */
    public String hashRecoveryCode(String code) {
        String norm = code == null ? "" : code.strip().replace("-", "").replace(" ", "").toUpperCase(java.util.Locale.ROOT);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(norm.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 không khả dụng");
        }
    }

    public String encrypt(String plain) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            return CIPHER_PREFIX + Base64.getEncoder().encodeToString(all);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Không mã hóa được khóa xác thực");
        }
    }

    public String decrypt(String stored) {
        if (stored == null || !stored.startsWith(CIPHER_PREFIX)) {
            throw new BusinessRuleViolationException("Không đọc được cấu hình xác thực hai bước. Vui lòng liên hệ quản trị viên.");
        }
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(CIPHER_PREFIX.length()));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES));
            return new String(c.doFinal(all, IV_BYTES, all.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new BusinessRuleViolationException("Không đọc được cấu hình xác thực hai bước. Vui lòng liên hệ quản trị viên.");
        }
    }

    static String base32Encode(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0, bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                sb.append(BASE32.charAt((buffer >> (bits - 5)) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) sb.append(BASE32.charAt((buffer << (5 - bits)) & 31));
        return sb.toString();
    }

    static byte[] base32Decode(String s) {
        String clean = s.strip().replace("=", "").replace(" ", "").toUpperCase(java.util.Locale.ROOT);
        byte[] out = new byte[clean.length() * 5 / 8];
        int buffer = 0, bits = 0, idx = 0;
        for (char ch : clean.toCharArray()) {
            int v = BASE32.indexOf(ch);
            if (v < 0) throw new IllegalArgumentException("Base32 không hợp lệ");
            buffer = (buffer << 5) | v;
            bits += 5;
            if (bits >= 8) {
                out[idx++] = (byte) ((buffer >> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        return out;
    }

    private static byte[] hmacSha256(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 không khả dụng");
        }
    }
}
