-- Kiểm soát chất lượng lồng tiếng (12/12/2026). Chỉ THÊM cột, không đụng dữ liệu cũ (NULL = chưa kiểm tra, chuỗi rỗng = đã kiểm và không có vấn đề).

-- Các cờ do AI Worker kiểm bằng code, cách nhau dấu phẩy: ASR_UNCERTAIN, UNTRANSLATED, SILENT, NUMBER_MISMATCH, NEGATION_LOST, MAX_SPEED, OVERRUN, CUT_OFF.
ALTER TABLE transcript_segments ADD COLUMN quality_flags VARCHAR(255) NULL;
-- Bản dịch đầy đủ trước khi AI rút gọn cho vừa thời lượng, để kiểm lại câu nào bị mất ý.
ALTER TABLE transcript_segments ADD COLUMN original_text TEXT NULL;
