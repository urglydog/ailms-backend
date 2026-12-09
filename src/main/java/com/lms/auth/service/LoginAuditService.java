package com.lms.auth.service;

import com.lms.auth.entity.LoginAuditLog;
import com.lms.auth.repository.LoginAuditLogRepository;
import com.lms.common.util.SafeErrors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** Ghi nhật ký đăng nhập. Best-effort: lỗi ghi nhật ký không bao giờ được làm hỏng việc đăng nhập. */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginAuditService {

    private final LoginAuditLogRepository repository;

    public void record(String email, boolean success, String reason, String ip, String userAgent) {
        try {
            LoginAuditLog row = new LoginAuditLog();
            row.setEmail(email == null ? "" : cut(email, 255));
            row.setSuccess(success);
            row.setReason(cut(reason, 40));
            row.setIp(cut(ip, 64));
            row.setUserAgent(cut(userAgent, 255));
            repository.save(row);
        } catch (Exception e) {
            log.warn("Không ghi được nhật ký đăng nhập: {}", SafeErrors.scrub(e));
        }
    }

    private static String cut(String s, int max) {
        return s == null ? null : (s.length() > max ? s.substring(0, max) : s);
    }
}
