# Kế hoạch LMS — cập nhật 16/12/2026 (sau khi rút gọn)

Phản biện ngày 18/12/2026. Bản đầy đủ trước khi rút gọn nằm trong lịch sử git của file này (commit `c8f7094`). Tài liệu tổng hợp 7 chức năng + bảo mật cho buổi phản biện: `/var/lms/TONG_HOP_CHUC_NANG_PHAN_BIEN.md`. Quy tắc làm việc: `/var/lms/CLAUDE.md`.

Đã chốt xong, không làm thêm: mobile (đã build lại IPA, video YouTube phát được); phiếu chấm AI (đã chấm); hạ tầng (giữ cấu hình hiện tại); diễn tập dùng dữ liệu có sẵn; phần test trình bày tập trung vào test tự động.

## Còn thiếu

- **Tên miền:** đang dùng `46.224.175.90.nip.io`. Khi mua tên miền phải đổi cùng lúc: `Caddyfile`, URL chuyển hướng Google OAuth (web + `google.oauth.mobile-redirect-uri`), `PAYOS_RETURN_URL`/`PAYOS_CANCEL_URL` và URL webhook trên trang PayOS, `lms.cors.allowed-origins`, `NEXT_PUBLIC_API_URL` trên Vercel, `.env` của mobile.
- **Bật xác thực hai bước cho tài khoản admin:** chưa tài khoản nào bật.
- **Tác vụ tự xóa video giám sát quá hạn:** thời hạn 365 ngày đã hiện ở quy định thi và chính sách riêng tư (`fe/lib/proctoring/retention.ts`), nhưng chưa có tác vụ xóa trên Backblaze B2. Video cũ nhất ghi ngày 25/09/2026, nên phải có tác vụ này trước **25/09/2027**.

## Lỗi đã biết, để sau khóa luận

- Discovery D-011 "tiếng Anh nâng cao" vẫn hiện khóa Advanced không liên quan.
- Quiz 82, 83 (khóa Unity) còn 2 câu không có đáp án đúng; chỉ giảng viên sửa được.
- Mindmap bài 2285 sinh sai cấu trúc (1/5 trong lần test 15/12); bước kiểm Mermaid chỉ xem dòng đầu.
- Khoảng trống test tự động: khóa tài khoản sau 5 lần sai mật khẩu, đăng ký, `requestGeneration` (học liệu), `generatePlan` (lộ trình), `review_moderation.py`, 3 tín hiệu của `AiLockScanService`.
- Safari iOS trên web có thể đứng khi nộp bài thi (đã quyết định dùng ứng dụng mobile thay vì vá web).

## Ghi chú vận hành

- Phát hành BE theo `docs/perf/QUY_TRINH_PHAT_HANH_BACKEND.md` (backend chạy bằng image `lms-backend:prod`, sửa mã trong `/var/lms/be` không đổi bản đang chạy). Có migration thì sao lưu DB trước.
- Code AI mount từ `../ai-worker`: sửa xong phải tạo lại container (`docker compose up -d --force-recreate --no-deps ai-api ai-worker ai-beat`).
- FE chỉ chạy trên Vercel; trên server chỉ `npm run lint` + `npx tsc --noEmit`.
