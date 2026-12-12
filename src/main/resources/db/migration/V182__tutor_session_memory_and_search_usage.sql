-- Bộ nhớ phiên Gia sư AI + ghi nhận lượt tìm Google (12/12/2026). Chỉ THÊM cột/khóa cấu hình, không đụng dữ liệu cũ.

-- Bản ghi nhớ Markdown ngắn của phiên chat, thay cho các tin đã cũ khi gửi ngữ cảnh cho AI (đỡ tốn token mà vẫn nhớ cả phiên).
-- memory_upto_message_id: mọi tin có id <= giá trị này đã nằm trong bản ghi nhớ, không cần gửi nguyên văn nữa.
ALTER TABLE chat_sessions ADD COLUMN memory_md TEXT NULL;
ALTER TABLE chat_sessions ADD COLUMN memory_upto_message_id BIGINT NULL;

-- Google tính tiền tìm kiếm theo từng truy vấn (Gemini 3 trở lên), tách khỏi tiền token.
ALTER TABLE ai_usage_logs ADD COLUMN search_queries INT NOT NULL DEFAULT 0;

INSERT INTO system_configs (config_key, config_value, description) VALUES
  ('AI_PRICE_SEARCH_USD_PER_1K', '14', 'Đơn giá tìm kiếm Google của Gemini (USD cho 1.000 truy vấn, sau khi hết lượt miễn phí trong tháng)'),
  ('AI_SEARCH_FREE_PER_MONTH', '5000', 'Số truy vấn tìm kiếm Google miễn phí mỗi tháng')
ON DUPLICATE KEY UPDATE config_key = config_key;
