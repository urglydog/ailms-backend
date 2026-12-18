package com.lms.auth.service;

import com.lms.auth.entity.LoginAuditLog;
import com.lms.auth.repository.LoginAuditLogRepository;
import com.lms.common.util.SafeErrors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Ghi nhật ký đăng nhập. Best-effort: lỗi ghi nhật ký không bao giờ được làm hỏng việc đăng nhập. */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginAuditService {

    private final LoginAuditLogRepository repository;

    /**
     * Ghi trong transaction riêng: khi được gọi từ một hàm có {@code @Transactional} (vd đăng nhập Google) rồi hàm đó ném lỗi
     * để từ chối đăng nhập, dòng nhật ký vẫn được lưu thay vì bị rollback cùng; lỗi ghi nhật ký cũng không làm hỏng transaction ngoài.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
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
