-- C1 (13/12/2026): giảng viên phải xác nhận có quyền dùng video YouTube; lưu thời điểm xác nhận, loại giấy phép và việc video có cho nhúng không.
ALTER TABLE lessons
    ADD COLUMN youtube_rights_confirmed_at DATETIME NULL,
    ADD COLUMN youtube_license VARCHAR(30) NULL,
    ADD COLUMN youtube_embeddable TINYINT(1) NULL;
