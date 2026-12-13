-- C2 (13/12/2026): ghi lại các chỉnh sửa trên khóa học ĐÃ xuất bản (tiêu đề, mô tả, ảnh bìa, video) để quản trị viên xem lại.
CREATE TABLE IF NOT EXISTS course_post_approval_edits (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    course_id BIGINT NOT NULL,
    field_name VARCHAR(30) NOT NULL,
    old_value TEXT NULL,
    new_value TEXT NULL,
    edited_by VARCHAR(255) NULL,
    reviewed_at DATETIME NULL,
    reviewed_by VARCHAR(255) NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NULL,
    CONSTRAINT fk_cpae_course FOREIGN KEY (course_id) REFERENCES courses(id) ON DELETE CASCADE
);

CREATE INDEX idx_cpae_reviewed_created ON course_post_approval_edits(reviewed_at, created_at);
CREATE INDEX idx_cpae_course ON course_post_approval_edits(course_id);
