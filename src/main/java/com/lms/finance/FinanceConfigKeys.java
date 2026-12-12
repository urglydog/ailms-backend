package com.lms.finance;

import com.lms.common.exception.InvalidRequestException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;

/**
 * Tên khóa + giá trị mặc định + kiểm tra hợp lệ của cấu hình tài chính trong {@code system_configs}
 * (11/11/2026, Epic hoàn tiền – chi trả). Khóa được seed ở V156; mặc định ở đây TRÙNG với seed và
 * là giá trị dự phòng khi đọc config lỗi/thiếu — để luồng thanh toán không bao giờ vỡ chỉ vì
 * cấu hình hỏng.
 */
public final class FinanceConfigKeys {

    public static final String REVENUE_ORGANIC_INSTRUCTOR_PCT = "REVENUE_ORGANIC_INSTRUCTOR_PCT";
    public static final String REVENUE_REFERRAL_INSTRUCTOR_PCT = "REVENUE_REFERRAL_INSTRUCTOR_PCT";
    public static final String REFUND_WINDOW_DAYS = "REFUND_WINDOW_DAYS";
    public static final String REFUND_MAX_PROGRESS_PCT = "REFUND_MAX_PROGRESS_PCT";
    public static final String REFUND_HOLIDAYS = "REFUND_HOLIDAYS";
    public static final String PAYOUT_HOLD_EXTRA_DAYS = "PAYOUT_HOLD_EXTRA_DAYS";
    public static final String PAYOUT_MIN_AMOUNT = "PAYOUT_MIN_AMOUNT";
    public static final String PAYOUT_DAYS_OF_MONTH = "PAYOUT_DAYS_OF_MONTH";
    public static final String DISPUTE_INSTRUCTOR_RESPONSE_HOURS = "DISPUTE_INSTRUCTOR_RESPONSE_HOURS";
    public static final String DISPUTE_APPEAL_DAYS = "DISPUTE_APPEAL_DAYS";
    public static final String REFUND_FLAG_RATE_PCT = "REFUND_FLAG_RATE_PCT";
    public static final String REFUND_FLAG_MIN_COUNT = "REFUND_FLAG_MIN_COUNT";
    public static final String DEBT_RESTRICT_DAYS = "DEBT_RESTRICT_DAYS";
    public static final String DEBT_SUSPEND_DAYS = "DEBT_SUSPEND_DAYS";
    public static final String DEBT_MIN_REPAY = "DEBT_MIN_REPAY";
    public static final String PAYOS_PAYOUT_ENABLED = "PAYOS_PAYOUT_ENABLED";
    public static final String PAYOS_PAYOUT_MAX_AMOUNT = "PAYOS_PAYOUT_MAX_AMOUNT";

    public static final BigDecimal DEFAULT_ORGANIC_INSTRUCTOR_PCT = new BigDecimal("37");
    public static final BigDecimal DEFAULT_REFERRAL_INSTRUCTOR_PCT = new BigDecimal("97");
    public static final int DEFAULT_REFUND_WINDOW_DAYS = 7;
    public static final int DEFAULT_PAYOUT_HOLD_EXTRA_DAYS = 3;

    private static final Set<String> PCT_KEYS =
            Set.of(REVENUE_ORGANIC_INSTRUCTOR_PCT, REVENUE_REFERRAL_INSTRUCTOR_PCT);

    private FinanceConfigKeys() {}

    /** Kiểm tra giá trị trước khi lưu (tài chính, hạn mức AI, báo cáo, chứng từ). Khóa không có quy tắc thì chỉ kiểm độ dài. */
    public static void validate(String key, String value) {
        if (value == null) {
            throw invalid(key, "không được để trống");
        }
        if (value.length() > 255) {
            throw invalid(key, "tối đa 255 ký tự");
        }
        String v = value.trim();
        if (PCT_KEYS.contains(key)) {
            BigDecimal pct = parseDecimal(key, v);
            if (pct.signum() < 0 || pct.compareTo(new BigDecimal("100")) > 0) {
                throw invalid(key, "phải trong khoảng 0–100");
            }
        } else if (REFUND_WINDOW_DAYS.equals(key)) {
            requireIntRange(key, v, 0, 90);
        } else if (REFUND_MAX_PROGRESS_PCT.equals(key)) {
            requireIntRange(key, v, 0, 100);
        } else if (PAYOUT_HOLD_EXTRA_DAYS.equals(key)) {
            requireIntRange(key, v, 0, 60);
        } else if (PAYOUT_MIN_AMOUNT.equals(key)) {
            requireIntRange(key, v, 0, 100_000_000);
        } else if (DISPUTE_APPEAL_DAYS.equals(key)) {
            requireIntRange(key, v, 1, 90);
        } else if (REFUND_FLAG_RATE_PCT.equals(key)) {
            requireIntRange(key, v, 1, 100);
        } else if (REFUND_FLAG_MIN_COUNT.equals(key)) {
            requireIntRange(key, v, 1, 1000);
        } else if (DEBT_RESTRICT_DAYS.equals(key) || DEBT_SUSPEND_DAYS.equals(key)) {
            requireIntRange(key, v, 1, 3650);
        } else if (DEBT_MIN_REPAY.equals(key)) {
            requireIntRange(key, v, 1000, 100_000_000);
        } else if (PAYOS_PAYOUT_ENABLED.equals(key)) {
            requireIntRange(key, v, 0, 1);
        } else if (PAYOS_PAYOUT_MAX_AMOUNT.equals(key)) {
            requireIntRange(key, v, 0, 100_000_000);
        } else if (DISPUTE_INSTRUCTOR_RESPONSE_HOURS.equals(key)) {
            requireIntRange(key, v, 1, 720);
        } else if (PAYOUT_DAYS_OF_MONTH.equals(key)) {
            validateDaysOfMonth(key, v);
        } else if (REFUND_HOLIDAYS.equals(key)) {
            validateHolidays(key, v);
        } else if (key.equals("REPORT_DAILY_ENABLED") || key.equals("REPORT_WEEKLY_ENABLED") || key.equals("REPORT_MONTHLY_ENABLED")
                || key.equals("STATEMENT_EMAIL_INSTRUCTORS")) {
            requireIntRange(key, v, 0, 1);
        } else if (key.startsWith("QUOTA_")) {
            // Hạn mức sử dụng AI mỗi ngày/giờ: số nguyên không âm, trần theo từng loại để gõ nhầm không mở toang hạn mức.
            requireIntRange(key, v, 0, key.equals("QUOTA_TUTOR") ? 10_000 : 1_000);
        } else if (key.equals("PAYOS_RETRY_COOLDOWN_MINUTES")) {
            requireIntRange(key, v, 0, 1_440);
        } else if (key.equals("PAYOS_MAX_ATTEMPTS")) {
            requireIntRange(key, v, 1, 20);
        } else if (key.equals("INVOICE_ISSUER_NOTE") && v.length() > 200) {
            throw invalid(key, "tối đa 200 ký tự");
        } else if (key.equals("AI_PRICE_INPUT_USD_PER_M") || key.equals("AI_PRICE_OUTPUT_USD_PER_M") || key.equals("AI_PRICE_EMBED_USD_PER_M")
                || key.equals("AI_PRICE_AUDIO_USD_PER_HOUR") || key.equals("AI_PRICE_SEARCH_USD_PER_1K")) {
            // Đơn giá USD: số không âm, tối đa 4 chữ số sau dấu chấm, tối đa 1000 USD cho mỗi đơn vị tính giá.
            if (!v.matches("\\d{1,4}(\\.\\d{1,4})?") || new BigDecimal(v).compareTo(new BigDecimal("1000")) > 0) {
                throw invalid(key, "phải là số không âm không quá 1000, tối đa 4 chữ số sau dấu chấm (vd 0.30)");
            }
        } else if (key.equals("AI_SEARCH_FREE_PER_MONTH")) {
            requireIntRange(key, v, 0, 1_000_000);
        } else if (key.equals("USD_VND_RATE")) {
            requireIntRange(key, v, 1_000, 100_000);
        } else if (key.equals("PUBLIC_INVOICE_LINK_ENABLED")) {
            requireIntRange(key, v, 0, 1);
        } else if (key.equals("REPORT_RECIPIENTS")) {
            validateRecipients(key, v);
        } else if (key.equals("INVOICE_ISSUER_NAME") && v.isBlank()) {
            throw invalid(key, "không được để trống");
        } else if (key.equals("INVOICE_EXCLUDED_EMAIL_SUFFIX") && !v.isEmpty() && (v.contains(" ") || v.contains("%") || v.contains("_"))) {
            throw invalid(key, "chỉ gồm đuôi email như @example.com, không chứa khoảng trắng, % hoặc _");
        }
    }

    /** Danh sách email cách nhau dấu phẩy (để trống = tất cả quản trị viên). */
    private static void validateRecipients(String key, String v) {
        if (v.isEmpty()) {
            return;
        }
        for (String part : v.split(",")) {
            String e = part.trim();
            if (!e.matches("[^@\\s,]+@[^@\\s,]+\\.[^@\\s,]+")) {
                throw invalid(key, "\"" + e + "\" không phải email hợp lệ; nhập các email cách nhau bằng dấu phẩy");
            }
        }
    }

    private static void validateDaysOfMonth(String key, String v) {
        if (v.isEmpty()) {
            throw invalid(key, "cần ít nhất 1 ngày (1–28)");
        }
        String[] parts = v.split(",");
        if (parts.length > 4) {
            throw invalid(key, "tối đa 4 ngày chi trả mỗi tháng");
        }
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (String p : parts) {
            requireIntRange(key, p.trim(), 1, 28);
            if (!seen.add(Integer.parseInt(p.trim()))) {
                throw invalid(key, "ngày " + p.trim() + " bị lặp");
            }
        }
    }

    private static void validateHolidays(String key, String v) {
        if (v.isEmpty()) {
            return;
        }
        String[] parts = v.split(",");
        if (parts.length > 60) {
            throw invalid(key, "tối đa 60 ngày");
        }
        java.util.Set<LocalDate> seen = new java.util.HashSet<>();
        for (String p : parts) {
            LocalDate d;
            try {
                d = LocalDate.parse(p.trim());
            } catch (DateTimeParseException e) {
                throw invalid(key, "ngày \"" + p.trim() + "\" không đúng dạng YYYY-MM-DD");
            }
            if (!seen.add(d)) {
                throw invalid(key, "ngày " + p.trim() + " bị lặp");
            }
        }
    }

    /** Số thập phân dạng thường (tối đa 2 chữ số lẻ), không dấu +/-, không ký hiệu khoa học (1e2), không khoảng trắng giữa chừng. */
    private static BigDecimal parseDecimal(String key, String v) {
        if (!v.matches("\\d{1,3}(\\.\\d{1,2})?")) {
            throw invalid(key, "phải là số không âm, tối đa 2 chữ số sau dấu chấm (vd 37 hoặc 97.5)");
        }
        return new BigDecimal(v);
    }

    private static void requireIntRange(String key, String v, int min, int max) {
        // Chỉ chữ số: loại số âm, số thập phân, dấu +, ký hiệu khoa học và chuỗi rỗng; tối đa 9 chữ số để không tràn int.
        if (!v.matches("\\d{1,9}")) {
            throw invalid(key, "phải là số nguyên không âm (chỉ gồm chữ số)");
        }
        int n = Integer.parseInt(v);
        if (n < min || n > max) {
            throw invalid(key, "phải trong khoảng " + min + "–" + max);
        }
    }

    private static InvalidRequestException invalid(String key, String reason) {
        return new InvalidRequestException("Cấu hình " + key + " không hợp lệ: " + reason);
    }
}
