-- ---------------------------------------------------------------------
-- GIÁM SÁT THI v2 (09/12/2026) — giảng viên duyệt kết quả giám sát + phân biệt nền tảng thi.
-- quiz_attempts:
--   client_platform  WEB | MOBILE — ghi lúc bắt đầu lượt thi (bản ghi hình gắn theo lượt thi nên
--                    lọc theo cột này là lọc được video web/mobile). Dữ liệu cũ mặc định WEB.
--   review_status    NONE | ACCEPTED | FALSE_POSITIVE | INVALIDATED — kết luận của giảng viên.
--   original_score   điểm máy chấm trước khi giảng viên sửa/hủy (NULL = chưa bị sửa).
-- quiz_attempt_violations:
--   dismissed        giảng viên đã đánh dấu là báo nhầm, không tính vào số đếm.
--   source           CLIENT (trình duyệt/ứng dụng gửi) | FRAME (máy chủ phân tích ảnh webcam).
-- proctoring_review_logs: nhật ký mọi thao tác duyệt (ai, lúc nào, làm gì, lý do).
-- ---------------------------------------------------------------------
ALTER TABLE quiz_attempts
    ADD COLUMN client_platform VARCHAR(10) NOT NULL DEFAULT 'WEB',
    ADD COLUMN review_status VARCHAR(20) NOT NULL DEFAULT 'NONE',
    ADD COLUMN reviewed_by BIGINT NULL,
    ADD COLUMN reviewed_at DATETIME NULL,
    ADD COLUMN review_note VARCHAR(1000) NULL,
    ADD COLUMN original_score DECIMAL(4,2) NULL;
CREATE INDEX idx_quiz_attempts_platform ON quiz_attempts (client_platform);
CREATE INDEX idx_quiz_attempts_review_status ON quiz_attempts (review_status);

ALTER TABLE quiz_attempt_violations
    ADD COLUMN dismissed BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN source VARCHAR(10) NOT NULL DEFAULT 'CLIENT';

CREATE TABLE proctoring_review_logs (
    id BIGINT NOT NULL AUTO_INCREMENT,
    attempt_id BIGINT NOT NULL,
    reviewer_id BIGINT NOT NULL,
    action VARCHAR(30) NOT NULL,
    note VARCHAR(1000) NULL,
    score_before DECIMAL(4,2) NULL,
    score_after DECIMAL(4,2) NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_proctoring_review_logs_attempt FOREIGN KEY (attempt_id) REFERENCES quiz_attempts (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE INDEX idx_proctoring_review_logs_attempt ON proctoring_review_logs (attempt_id);
