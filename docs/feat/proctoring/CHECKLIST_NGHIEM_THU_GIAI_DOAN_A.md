# Nghiệm thu Giai đoạn A — Giám sát thi: gia cố phía BE

> Phạm vi: **chỉ repo `be`**. Không đổi FE, ai-worker, mobile, DB (không có migration), `.env`.
> Nhánh: `feat/proctoring-a-be-hardening` (tách từ `develop`).

## Thay đổi

| File | Nội dung |
|---|---|
| `material/service/ProctoringSettings.java` (mới) | Cấu hình đọc từ biến môi trường (xem mục Quay lui) |
| `material/service/ProctoringFrameClient.java` (mới) | Gọi `analyze-frame` với `RestTemplate` riêng (timeout) + giới hạn đồng thời; lỗi/hết chỗ thì trả `null` (fail-open) |
| `material/service/QuizService.java` | (1) Whitelist loại vi phạm trong `recordViolation`, bảng nhãn thêm `SCREENSHOT` + 7 loại v2. (2) `analyzeProctorFrame` bỏ `@Transactional`, tách 3 bước: đọc quyền → gọi AI-worker (ngoài giao dịch) → ghi vi phạm |
| `QuizProctoringTest.java`, `ProctoringFrameClientTest.java` (mới) | 11 test |

Vì sao có "chỉ ghi nhận" (advisory): tín hiệu thị giác mới (ánh mắt, môi, điện thoại, sách) chưa hiệu chỉnh trên dữ liệu thật.
Nếu tính vào số đếm, một lần báo nhầm có thể làm học viên bị tự nộp bài giữa chừng. Ở chế độ này giảng viên vẫn thấy đầy đủ
trong video/danh sách vi phạm và AI chấm rủi ro vẫn tính; chỉ số đếm tự nộp bài không tăng.

Hành vi API không đổi hình dạng (không đổi JSON). Khác biệt duy nhất nhìn thấy được:
`POST /api/v1/quizzes/attempts/{id}/violations` với `type` lạ trả **400** thay vì lưu.

## Biến môi trường (đều có mặc định, không bắt buộc đặt)

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `PROCTORING_VIOLATION_TYPES_ENFORCE` | `true` | `false` = nhận mọi chuỗi `type` như trước |
| `PROCTORING_VIOLATION_TYPES_ADVISORY` | `EYE_GAZE_AWAY,LIP_MOVEMENT,TALKING_DETECTED,PHONE_DETECTED,BOOK_DETECTED` | Các loại chỉ **ghi nhận cho giảng viên xem**, KHÔNG cộng số đếm và KHÔNG gây tự nộp bài. Đặt rỗng = mọi loại đều tính (làm sau khi đã hiệu chỉnh ngưỡng ở FE) |
| `PROCTORING_FRAME_MAX_CONCURRENT` | `8` | Số lời gọi analyze-frame đồng thời tối đa; quá số này thì bỏ qua lượt quét |
| `PROCTORING_FRAME_CONNECT_TIMEOUT_MS` | `2000` | Chờ kết nối AI-worker |
| `PROCTORING_FRAME_READ_TIMEOUT_MS` | `8000` | Chờ AI-worker trả lời |

Cần thêm 4 dòng ánh xạ trong `docker-compose.yml` nếu muốn đổi bằng `.env` (chưa làm, vì mặc định đã đủ; chỉ làm nếu cần chỉnh).

## Quay lui

1. **Nhanh (không build):** nếu bài thi bị chặn nhầm loại vi phạm → đặt `PROCTORING_VIOLATION_TYPES_ENFORCE=false` rồi `docker compose up -d --no-deps backend`.
2. **Về bản cũ:** `docker tag lms-backend:prev lms-backend:prod && cd /var/lms/be && docker compose up -d --no-deps backend`. Không có migration nên quay lui an toàn.
3. Trước khi phát hành phải `docker tag lms-backend:prod lms-backend:prev` (xem `docs/perf/QUY_TRINH_PHAT_HANH_BACKEND.md`).

## Checklist kiểm thử chức năng (sau khi phát hành)

Chuẩn bị: một quiz `isProctored = true`, một tài khoản học viên đang làm bài (`attemptId` đang `IN_PROGRESS`).

| # | Làm gì | Kết quả đúng |
|---|---|---|
| 1 | Web: vào bài thi giám sát, chuyển tab 1 lần | Ghi vi phạm `TAB_SWITCH`, bộ đếm tăng 1, giảng viên thấy trong trang Giám sát |
| 2 | `POST .../violations` với `type` = `PHONE_DETECTED` | 200, lưu được |
| 3 | `POST .../violations` với `type` = `XYZ_LA` | **400**, không lưu dòng nào, bộ đếm không đổi |
| 3b | `POST .../violations` với `type` = `LIP_MOVEMENT` khi bộ đếm đang 2/3 | 200, trả `violationCount=2`, `shouldAutoSubmit=false`; dòng vi phạm vẫn hiện ở trang giảng viên |
| 4 | Đặt `PROCTORING_VIOLATION_TYPES_ENFORCE=false`, lặp bước 3 | 200, lưu được (hành vi cũ) — rồi đặt lại `true` |
| 5 | Web: ngồi trước camera bình thường 2–3 phút | Không có vi phạm; không báo lỗi trên màn hình thi |
| 6 | Web: che camera / đi khỏi khung >6 giây | Ghi `NO_FACE` (qua Gemini, có câu giải thích trong chi tiết) |
| 7 | **Dừng `lms_ai_api`** (`docker stop lms_ai_api`), tiếp tục thi 1–2 phút, rồi bật lại | Bài thi KHÔNG bị lỗi/đứng, không có vi phạm "ma"; log BE có `Phan tich khung hinh giam sat that bai` |
| 8 | Gửi nhiều `proctor-frame` đồng thời (> `MAX_CONCURRENT`) | Các lượt dư trả 200 với `flagged=false`, `personCount=null`; log BE có `het cho dong thoi` |
| 9 | Trong lúc có người thi: xem Hikari (`hikaricp_connections_active` ở Grafana/Prometheus) | Số kết nối đang dùng không tăng theo số lượt gọi Gemini (trước đây mỗi lượt giữ 1 kết nối 1–3 giây) |
| 10 | Nộp bài có vi phạm | Giảng viên vẫn thấy mức rủi ro AI (`LOW/MEDIUM/HIGH`) và giải thích; loại `SCREENSHOT` hiện nhãn tiếng Việt trong prompt |
| 11 | **Mobile (APK hiện có):** làm bài thi giám sát, rời app 1 lần, chụp màn hình 1 lần | Ghi `TAB_SWITCH` và `SCREENSHOT` thành công, không lỗi 400 |
| 12 | Mobile: để ảnh khung hình tự gửi (30–60 giây) | Không lỗi; kết quả bình thường |

Kiểm tra chung: `docker logs lms_backend | grep ' ERROR '` không có dòng mới; `/actuator/health` = `UP`.

## Ngoài phạm vi (cố ý chưa làm)

- `assessRisk` (chấm rủi ro lúc nộp bài) vẫn dùng `RestTemplate` dùng chung không timeout — chạy nền, không chặn học viên. Đề xuất xử lý riêng.
- FE backoff khi BE bỏ qua lượt quét (phản hồi `flagged=false` + `personCount=null`): làm ở Giai đoạn B (FE).
- `FE`/`mobile` thêm type mới vào `ViolationType`: Giai đoạn B.
