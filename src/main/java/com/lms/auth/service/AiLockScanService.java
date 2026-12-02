package com.lms.auth.service;

import com.lms.auth.entity.User;
import com.lms.auth.repository.UserRepository;
import com.lms.common.repository.AiUsageLogRepository;
import com.lms.common.service.NotificationService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Auto-ban bằng AI (25/09/2026) — thiết kế human-in-the-loop: job định kỳ (gọi bởi Celery beat
 * của ai-worker, xem {@code app/tasks/maintenance.py::scan_ai_lock_proposals}) quét tín hiệu bất
 * thường và chỉ tạo ĐỀ XUẤT khoá ({@code User.aiLockProposedAt/Reason}) — KHÔNG tự khoá ngay.
 * Admin xem lý do cụ thể ở `GET /api/v1/admin/ai-lock-proposals` rồi mới quyết định.
 *
 * <p>3 tín hiệu:
 * <ol>
 *   <li>Quota gần cạn LIÊN TỤC N ngày gần nhất (mặc định 3) — số request/ngày đạt/vượt
 *       {@code daily-request-threshold}.</li>
 *   <li>Tần suất bất thường — có phút nào trong 24h gần nhất vượt {@code per-minute-threshold}
 *       request (dấu hiệu script/bot).</li>
 *   <li>Tiêu thụ token bất thường (27/09/2026, chống Denial of Wallet qua Prompt Injection) —
 *       tổng {@code total_tokens} trong {@code token-window-minutes} phút gần nhất vượt
 *       {@code token-threshold}, BẤT KỂ số request là 1 hay 10 (khác tín hiệu 2 chỉ đếm số
 *       lượng request, không đếm được 1 request "nhồi" quá nhiều token qua context dài).</li>
 * </ol>
 * Đạt 1 trong 3 tín hiệu → tạo đề xuất (chỉ khi chưa bị khoá và chưa có đề xuất đang chờ xử lý,
 * tránh ghi đè đề xuất cũ).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiLockScanService {

    private final AiUsageLogRepository aiUsageLogRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;

    @Value("${lms.ai-lock.daily-request-threshold}")
    private long dailyRequestThreshold;

    @Value("${lms.ai-lock.consecutive-days}")
    private int consecutiveDays;

    @Value("${lms.ai-lock.per-minute-threshold}")
    private long perMinuteThreshold;

    @Value("${lms.ai-lock.token-threshold}")
    private long tokenThreshold;

    @Value("${lms.ai-lock.token-window-minutes}")
    private int tokenWindowMinutes;

    @Transactional
    public int scan() {
        LocalDateTime lookback = LocalDate.now().minusDays(consecutiveDays).atStartOfDay();
        List<Long> activeUserIds = aiUsageLogRepository.findDistinctActiveUserIdsSince(lookback);

        int proposalsCreated = 0;
        for (Long userId : activeUserIds) {
            if (userId == null) {
                continue; // Lời gọi AI không gắn người dùng (lồng tiếng, giám sát...) — findById(null) sẽ làm hỏng cả lượt quét.
            }
            User user = userRepository.findById(userId).orElse(null);
            if (user == null || Boolean.TRUE.equals(user.getIsAiLocked()) || user.getAiLockProposedAt() != null) {
                continue; // Đã khoá hoặc đã có đề xuất đang chờ Admin xử lý — không ghi đè.
            }

            String reason = detectSignal(userId);
            if (reason != null) {
                user.setAiLockProposedAt(LocalDateTime.now());
                user.setAiLockProposedReason(reason);
                userRepository.save(user);
                proposalsCreated++;
                log.info("Tao de xuat khoa AI cho user {}: {}", userId, reason);

                // (23/10/2026, sửa bug thật) — trước đây chỉ ghi vào DB, Admin không có cách nào
                // biết chủ động ngoài tự vào /admin/users xem banner. Không lo bị gọi lặp vì
                // nhánh continue phía trên đã chặn tạo đề xuất trùng cho tới khi Admin xử lý xong.
                String userEmail = user.getEmail();
                userRepository.findByRole(com.lms.common.enums.Role.ADMIN).forEach(admin ->
                        notificationService.notify(admin.getId(), "AI_LOCK_PROPOSED", "Đề xuất khóa AI mới",
                                userEmail + " — " + reason, "/admin/users"));
            }
        }
        return proposalsCreated;
    }

    private String detectSignal(Long userId) {
        // Tín hiệu 1 — quota gần cạn liên tục N ngày gần nhất.
        List<Map<String, Object>> dailyCounts = aiUsageLogRepository.getDailyRequestCountForUser(
                userId, LocalDate.now().minusDays(consecutiveDays).atStartOfDay());
        long consecutiveHighDays = 0;
        LocalDate expectedDay = null;
        for (Map<String, Object> row : dailyCounts) {
            // dailyCounts chỉ có 1 dòng cho MỖI NGÀY CÓ HOẠT ĐỘNG (GROUP BY), ngày không có
            // request nào không xuất hiện trong danh sách — phải tự kiểm tra khoảng cách ngày
            // giữa 2 dòng liên tiếp, không được suy diễn "liền kề trong list" = "liền kề lịch".
            LocalDate day = toLocalDate(row.get("day"));
            if (expectedDay != null && !day.equals(expectedDay)) {
                break; // có ngày hoàn toàn không hoạt động xen giữa — gãy chuỗi liên tục.
            }
            long count = ((Number) row.get("requestCount")).longValue();
            if (count >= dailyRequestThreshold) {
                consecutiveHighDays++;
                expectedDay = day.minusDays(1);
            } else {
                break; // dailyCounts đã sắp xếp DESC theo ngày — gãy chuỗi liên tục thì dừng.
            }
        }
        if (consecutiveHighDays >= consecutiveDays) {
            return String.format("Dùng AI ở mức cao (>= %d request/ngày) liên tục %d ngày gần nhất.",
                    dailyRequestThreshold, consecutiveHighDays);
        }

        // Tín hiệu 2 — tần suất bất thường trong 24h gần nhất.
        List<Map<String, Object>> perMinute = aiUsageLogRepository.getPerMinuteRequestCountForUser(
                userId, LocalDateTime.now().minusHours(24));
        if (!perMinute.isEmpty()) {
            long maxPerMinute = ((Number) perMinute.get(0).get("requestCount")).longValue();
            if (maxPerMinute > perMinuteThreshold) {
                return String.format("Tần suất bất thường: %d request trong 1 phút (ngưỡng %d) — dấu hiệu script/bot.",
                        maxPerMinute, perMinuteThreshold);
            }
        }

        // Tín hiệu 3 — tiêu thụ token bất thường trong khoảng thời gian gần nhất.
        long totalTokens = aiUsageLogRepository.getTotalTokensForUserSince(
                userId, LocalDateTime.now().minusMinutes(tokenWindowMinutes));
        if (totalTokens > tokenThreshold) {
            return String.format("Tiêu thụ token bất thường: %d token trong %d phút gần nhất (ngưỡng %d).",
                    totalTokens, tokenWindowMinutes, tokenThreshold);
        }

        return null;
    }

    /** Kết quả `FUNCTION('DATE', ...)` qua Hibernate thường là {@link java.sql.Date}, nhưng chuẩn
     * hoá luôn các kiểu ngày phổ biến khác để không phụ thuộc driver/version cụ thể. */
    private LocalDate toLocalDate(Object value) {
        if (value instanceof LocalDate localDate) {
            return localDate;
        }
        if (value instanceof java.sql.Date sqlDate) {
            return sqlDate.toLocalDate();
        }
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime.toLocalDate();
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        }
        throw new IllegalStateException("Kieu ngay khong ho tro tu query: "
                + (value == null ? "null" : value.getClass()));
    }
}
