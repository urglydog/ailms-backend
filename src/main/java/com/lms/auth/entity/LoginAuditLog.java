package com.lms.auth.entity;

import com.lms.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** Một lần đăng nhập (thành công hoặc thất bại) — xem migration V180. */
@Entity
@Table(name = "login_audit_logs")
@Getter
@Setter
public class LoginAuditLog extends BaseEntity {

    @Column(name = "email", nullable = false, length = 255)
    private String email;

    @Column(name = "success", nullable = false)
    private boolean success;

    /** BAD_CREDENTIALS | LOCKED_EMAIL | LOCKED_IP | OK ... */
    @Column(name = "reason", length = 40)
    private String reason;

    @Column(name = "ip", length = 64)
    private String ip;

    @Column(name = "user_agent", length = 255)
    private String userAgent;
}
