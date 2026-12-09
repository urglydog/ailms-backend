-- ---------------------------------------------------------------------
-- BẢO MẬT (09/12/2026) — nhật ký đăng nhập: mỗi lần đăng nhập thành công/thất bại ghi 1 dòng
-- (thời điểm, IP, thiết bị, kết quả). Phục vụ điều tra khi nghi ngờ tài khoản bị dò mật khẩu.
-- email lưu đúng chuỗi người dùng gõ (đã chuẩn hóa chữ thường) — kể cả email không tồn tại.
-- ---------------------------------------------------------------------
CREATE TABLE login_audit_logs (
    id BIGINT NOT NULL AUTO_INCREMENT,
    email VARCHAR(255) NOT NULL,
    success BOOLEAN NOT NULL,
    reason VARCHAR(40) NULL,
    ip VARCHAR(64) NULL,
    user_agent VARCHAR(255) NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE INDEX idx_login_audit_email_created ON login_audit_logs (email, created_at);
CREATE INDEX idx_login_audit_ip_created ON login_audit_logs (ip, created_at);
