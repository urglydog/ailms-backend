package com.lms.common.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.regex.Pattern;

/**
 * Xử lý an toàn nội dung lỗi trước khi ghi log hoặc trả cho người dùng.
 *
 * <p>Vì sao cần: {@code e.getMessage()} của lỗi gọi HTTP/kho lưu trữ thường chứa NGUYÊN URL đã gọi. Với YouTube Data API
 * khóa nằm ngay trong URL ({@code ?key=...}), nên {@code throw new InvalidRequestException("..." + e.getMessage())} đưa
 * khóa API ra tận trình duyệt người dùng, và {@code log.error(..., e.getMessage())} đưa khóa vào file log (log hay được gửi
 * cho người khác để nhờ gỡ lỗi). Quy ước: <b>không bao giờ</b> nối {@code getMessage()} vào chữ hiển thị cho người dùng
 * ({@link #forClient}); log lỗi dùng {@link #scrub}.
 */
public final class SafeErrors {

    private static final Logger LOG = LoggerFactory.getLogger(SafeErrors.class);
    private static final int MAX_LEN = 300;

    private static final Pattern URL_SECRET_PARAM = Pattern.compile(
            "([?&;](?:key|api[_-]?key|token|access[_-]?token|secret|password|signature|sig|auth)=)[^&\\s\"'<>]+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern GOOGLE_KEY = Pattern.compile("AIza[0-9A-Za-z_\\-]{20,}");
    private static final Pattern BEARER = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=\\-]{8,}");
    private static final Pattern JWT = Pattern.compile("eyJ[A-Za-z0-9_\\-]{5,}\\.[A-Za-z0-9_\\-]{5,}\\.[A-Za-z0-9_\\-]{5,}");
    private static final Pattern URL_CREDENTIALS = Pattern.compile("(://)[^/\\s:@]+:[^/\\s@]+@");
    private static final Pattern SECRET_HEADER = Pattern.compile(
            "(?i)((?:x-internal-token|authorization|x-api-key|x-goog-api-key)[\\s:=\"']{1,4})(?!<redacted>)[^\\s,;\"'&]+");

    private SafeErrors() {}

    /** Che khóa/token/mật khẩu còn sót trong một chuỗi bất kỳ. */
    public static String redact(String text) {
        if (text == null) {
            return null;
        }
        String s = URL_SECRET_PARAM.matcher(text).replaceAll("$1<redacted>");
        s = GOOGLE_KEY.matcher(s).replaceAll("<redacted>");
        s = JWT.matcher(s).replaceAll("<redacted>");
        s = BEARER.matcher(s).replaceAll("$1<redacted>");
        s = URL_CREDENTIALS.matcher(s).replaceAll("$1<redacted>@");
        s = SECRET_HEADER.matcher(s).replaceAll("$1<redacted>");
        return s;
    }

    /** Tên lớp lỗi + thông điệp đã che bí mật, cắt ngắn — dùng thay {@code e.getMessage()} trong log. */
    public static String scrub(Throwable e) {
        if (e == null) {
            return "null";
        }
        String msg = redact(e.getMessage());
        String out = e.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg);
        return out.length() > MAX_LEN ? out.substring(0, MAX_LEN) + "…" : out;
    }

    /**
     * Dùng khi nối vào thông báo lỗi trả cho người dùng: ghi chi tiết (đã che) vào log và trả một câu chung, tuyệt đối không
     * để lộ nội dung lỗi gốc.
     */
    public static String forClient(Throwable e) {
        LOG.warn("Lỗi được ẩn khỏi người dùng: {}", scrub(e));
        return "Bạn vui lòng thử lại sau ít phút; nếu lỗi tiếp diễn, hãy liên hệ bộ phận hỗ trợ.";
    }

    /** {@code nguyenvana@gmail.com} → {@code ng***@gmail.com} — log không nên chứa địa chỉ email đầy đủ. */
    public static String maskEmail(String email) {
        if (email == null) {
            return "null";
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return "***";
        }
        return email.substring(0, Math.min(2, at)) + "***" + email.substring(at);
    }
}
