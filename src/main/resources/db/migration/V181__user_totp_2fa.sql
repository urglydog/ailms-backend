-- Xác thực hai bước (TOTP) tùy chọn cho Giảng viên/Quản trị (09/12/2026).
-- totp_secret_enc: khóa TOTP đã mã hóa AES-256-GCM (không lưu bản rõ); totp_recovery_hashes: băm SHA-256 các mã khôi phục
-- còn dùng được, ngăn cách bằng dấu phẩy (mỗi mã dùng 1 lần).
ALTER TABLE users
    ADD COLUMN totp_enabled TINYINT(1) NOT NULL DEFAULT 0,
    ADD COLUMN totp_secret_enc VARCHAR(255) NULL,
    ADD COLUMN totp_recovery_hashes VARCHAR(1000) NULL,
    ADD COLUMN totp_enabled_at DATETIME NULL;
