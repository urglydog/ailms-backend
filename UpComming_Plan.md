# Kế hoạch phát triển LMS — cập nhật 15/12/2026

> Bản đầy đủ trước khi dọn: `docs/archive/UpComming_Plan_20261128_truoc_khi_don_viec_xong.md`; các bản cũ hơn: `docs/archive/UpComming_Plan_20261121_truoc_khi_tinh_gon.md`, `docs/archive/UpComming_Plan_20261115_truoc_khi_don.md`. Chi tiết epic thanh toán/hoàn tiền/chi trả: `docs/PAYMENT_PAYOUT_EPIC.md`; hóa đơn: `docs/INVOICE_AND_REPORTING_PLAN.md`. Quy tắc làm việc: `/var/lms/CLAUDE.md`.
>
> **Đã xong, không còn ở đây:** toàn bộ epic hoàn tiền – chi trả – công nợ – quảng bá – hóa đơn – theo dõi chi phí AI (V169–V178); hạ tầng + bảo mật + giám sát (image `lms-backend:prod`, giới hạn RAM/log, sao lưu MySQL mã hoá + khôi phục thử, Caddy chặn nội bộ, Hetzner Firewall + Backups, Prometheus/Grafana/Telegram, UptimeRobot, diễn tập Redis/MySQL/backend crash); **đo tải k6 lần B** (`docs/perf/DO_TAI_K6_LAN_B_20261128.md`); rà bảo mật tự động 207 endpoint; vá IDOR flashcard/học liệu Official/kế hoạch học (INSTRUCTOR); quảng bá hết hạn; Google không ghi đè tên/ảnh; mục cấu hình F đã kiểm. **Mobile:** xem mục 3 — mọi thứ đã xong và test đạt trừ video YouTube chưa lên hình.
> Quyết định hạ tầng đã chốt: giữ Hetzner CX23 (2 vCPU, ~3,8 GB), **không dựng cân bằng tải thật**, trình bày phương án + điều kiện chưa thoả trong báo cáo (`docs/perf/KIEN_TRUC_VA_CAN_BANG_TAI.md`).

---

## CẬP NHẬT 15/12/2026 — đọc mục này trước (ghi đè mục 13/12 và mục 2G bên dưới ở chỗ khác nhau)

**Phản biện ngày 18/12** (không phải 16/12). Credit Google đã nạp lại, còn khoảng 144.000đ.

### Đã rà lại bằng chứng trong mã và git (ghi nhận 15/12)
| Việc trong mục 2G cũ | Hiện trạng thật |
|---|---|
| 2G.8 Giọng đọc flashcard không dừng khi quay lại | **Xong** (`speechSynthesis.cancel` có ở `FlashcardStudyMode.tsx`, `FlashcardViewer.tsx`) |
| 2G.9 Đưa bản vá BE vào `develop` | **Xong** (`origin/develop` đã chứa mọi commit của `feat/additional-features`, PR #272) |
| Nâng Spring Boot/Tika, Next.js | **Xong** (Spring Boot 3.5.16, Tika 3.2.3, Next.js 15.5.29) |
| 2G.3 Điểm 0.00 ở lượt 96–100 | **Đã giải thích:** cả 5 lượt (quiz 41, ngày 07/11) nộp mà không chọn đáp án nào (0/10 câu có lựa chọn); lượt 96, 97 tự nộp sau 3 vi phạm. Là bài nộp trống, không phải lỗi chấm điểm |
| 2G.4 i18n, 2G.5 diễn tập, B2 riêng tư | Đã làm theo các mục 28/11 và 13/12 |
| Quét bí mật (gitleaks) trong CI | **Chưa có** (`ci.yml` của be/fe/ai-worker không có bước này) |
| Dòng `8443:443` trong `docker-compose.yml` | **Chưa xoá** (còn ở dòng 388); để sau phản biện, vì sửa cần tạo lại Caddy |

### Đã làm ngày 15/12
- **Dọn khóa Unity:** ẩn mềm 5 bộ chưa gắn vào đâu (flashcard 21, 79; sơ đồ 31; quiz 57, 80). **Giữ** quiz 83 (59 lượt làm), quiz 82 và sơ đồ 35 (đã gắn bài 27, 25), quiz 92 (gắn chương 13). Bản sao lưu DB: `/home/dev-thien/backups/lms_db_pre_unity_cleanup_20261215.sql.gz`. **Còn rủi ro:** quiz 82 và 83 vẫn có 2 câu không có đáp án đúng; chỉ giảng viên sửa được vì cần biết đáp án đúng.
- **Test AI lần cuối** (Discovery 60 lượt, học liệu 16 lượt, giám sát thi 30 lượt): báo cáo ở `ai-worker/evals/ket_qua/2026-12-15_server/` (không đưa lên git, repo công khai), bản nén `/home/dev-thien/ket_qua_test_ai_2026-12-15.tar.gz`. Bắt đầu đọc từ `DOC_TRUOC.md`. Chi phí AI thật ≈ 4.800–9.300đ. Chưa đạt lúc test đầu: Discovery D-008, D-016, khóa 92/12/11 lọt vào kết quả SQL, tốc độ 95% ≤ 6,0 giây (đã sửa, xem dòng kế); sơ đồ 2285 sai cấu trúc.
- **Sửa Discovery (ai-worker `e100fdc`, chưa nạp vào container đang chạy):** nguyên nhân là câu tiếng Việt luôn cho điểm cao hơn với 7 khóa viết tiếng Việt (1, 3, 11, 12, 13, 24, 92), ngưỡng cứng 0,65 loại khóa đúng của câu nói vòng, và chữ "máy" kéo "máy tính" vào "máy bay". Sửa bằng cụm tiếng Anh `keywordEn` + chọn khóa theo điểm tương đối. Chạy lại 20 câu × 3: độ chính xác 61,9% → 86,4%, 95% lượt ≤ 4,6 giây. **Còn lỗi:** D-011 "tiếng Anh nâng cao" hiện khóa Advanced không liên quan. Báo cáo ở `ai-worker/evals/ket_qua/2026-12-15_discovery_sau_sua/PHAN_TICH_DISCOVERY.md`. **Cần tạo lại container `ai-api` để bản sửa có hiệu lực:** `docker compose up -d --force-recreate --no-deps ai-api`.
- **Học liệu giữ lại để dùng:** 12 học liệu mã 93–104 (khóa 8, 9, 92), chưa gắn cho bài nào; giảng viên gắn khi cần.
- **Chi phí Gia sư:** phân tích ở `PHAN_TICH_CHI_PHI_GIA_SU.md` cùng thư mục. Trung bình ~100đ/câu trên server; lượt test 13/12 không có trong nhật ký server nên cần xem Google AI Studio.
- **Mobile `main` (6c5f1b8):** thông tin bài thi lấy từ máy chủ; điểm hiện /10 hai chữ số; báo lượt cũ không còn chi tiết; làm mới điểm khi giảng viên đổi điểm; Gia sư nhớ phiên đang mở khi đổi bài; lưu ý AI ở khung tìm khóa học. **Cần build lại IPA.**

### Còn mở sau 15/12
- Mobile: video YouTube chưa lên hình; chưa test Android; chưa kiểm trên thiết bị: giữ sáng màn hình, tải lại video sau khi đóng app, đăng nhập hai bước, giám sát thi sau cải tiến.
- Hai người chấm phiếu `phieu_cham/` (Discovery, quiz, flashcard, mindmap); Discovery D-011 (lọc trình độ Nâng cao hiện khóa không liên quan).
- gitleaks trong CI; dòng `8443:443`; exporter MySQL/Redis; diễn tập sự cố (mục 2D); test chuyên sâu công nợ và đường lỗi PayOS (mục 2A).

---

## CẬP NHẬT 13/12/2026 — đọc mục này trước (các mục bên dưới là hiện trạng cuối tháng 11)

Bảo vệ 16/12; phát hành cuối chậm nhất tối 14/12. Lịch chi tiết: `PHAN_BIEN/07_KE_HOACH_DEN_16-12.md`. Số liệu kiểm tra: `fe/docs/AI/Test/KET_QUA_SERVER_13-12-2026.md`.

### Đã phát hành ngày 13/12
| Việc | Ở đâu |
|---|---|
| Discovery: tối đa 6 khóa, lọc giá và trình độ, nạp đủ 262 khóa vào kho tìm kiếm | ai-worker |
| Giám sát thi: không gửi ảnh camera lên Gemini; "không thấy mặt / nhiều mặt" là gợi ý; mức rủi ro "Chưa đánh giá được" | BE, FE, ai-worker, mobile |
| Sửa lỗi: mất khung quy định sau khi nộp bài; gợi ý sách/điện thoại bị nuốt | FE, mobile |
| C1 cam kết quyền dùng video YouTube (V184) | BE, FE |
| C2 tab "Đã sửa sau duyệt" cho quản trị viên (V185) | BE, FE |
| C3 thông tin bài thi lấy từ máy chủ; lượt thi cũ có câu giải thích | BE, FE |
| Đăng nhập hai bước trên ứng dụng; lịch sử làm bài có điểm /10 | mobile (`main`), **cần build lại IPA** |
| Sao lưu ngoài máy lên Backblaze B2, khôi phục thử đạt | máy chủ |
| Đối chiếu học liệu AI sinh với bài học: 478/498 mục khớp (`fe/docs/AI/Test/KIEM_CHONG_BIA_HOC_LIEU_13-12-2026.md`, chưa có người kiểm lại) | tài liệu |
| Nhập CSV quiz và flashcard: dòng lệch cột hoặc đáp án không hợp lệ bị từ chối kèm lý do | BE |

BE quay lại được bằng `lms-backend:prev`; bản sao lưu DB trước V184: `/home/dev-thien/backups/lms_db_pre_V184_20261213_1153.sql.gz`.

### Chờ kiểm chứng
- Discovery với Gemini thật (cần nạp credit Google).
- C1, C2, C3 trên giao diện (mới xem form YouTube có ô xác nhận).
- Ứng dụng sau khi build IPA: đăng nhập hai bước, giám sát thi.

### Chưa làm
- **AI sinh học liệu:** giữ nguyên luồng hiện tại (kể cả bước dịch). Đã đối chiếu xong, còn việc tự kiểm lại 20 mục có vấn đề.
- **Dữ liệu cần dọn trước 16/12** (khoá Unity): quiz 80, 82, 83 có câu không có đáp án đúng; quiz 92 "test"; chi tiết ở mục 6 của báo cáo đối chiếu.
- C5 vá thư viện AI worker; C6 bật CSP chặn thật (chờ xem Console).
- Giám sát thi: thời hạn lưu video, đường dẫn tạm, ô đồng ý riêng.

### Việc của chủ dự án
Nạp credit Google · merge PR FE nếu chưa · build IPA · xem Console cho CSP · `npm audit fix` FE · bật 2FA cho admin (sau khi có IPA mới) · chạy thử toàn bộ 15/12 · báo cáo và slide.

---

## LỘ TRÌNH ĐẾN HẠN CUỐI

| Giai đoạn | Nội dung | Trạng thái |
|---|---|---|
| Web + hạ tầng | Test chức năng, hiệu suất, hạ tầng, bảo mật | **Xong phần lớn, tạm đóng băng** — việc nhỏ còn lại ở mục 2G |
| **Cuối tuần 28–29/11** | **TÀI LIỆU** (mục 4) | Chủ dự án tự viết |
| Trước ngày báo cáo hội đồng | Mục 2G (web) + video YouTube mobile + test Android | Làm lần cuối, sau khi có tài liệu |

---

## 2. WEB — VIỆC CÒN LẠI

Hiện trạng server: **1 máy Hetzner CX23, 2 vCPU, ~3,8 GB RAM, đĩa 40 GB**, Docker Compose một máy: Caddy (HTTPS) → backend (image prod) / ai-api; MySQL, Redis, ai-worker (Celery 1 node), mailpit, adminer (chỉ localhost). FE chạy trên Vercel.

### A. Test chuyên sâu còn lại (ghi kết quả vào `docs/`)
- **Giảng viên/admin chưa ai chạy trọn:** công nợ (tạo nợ vượt số dư → trả bằng QR); khiếu nại do giảng viên gửi; 3 ca cũ `RESOLVED_REFUNDED` còn PAID cần xử lý tay từng ca.
- **Đường lỗi PayOS chưa thử:** tài khoản sai, vượt hạn mức, thiếu số dư (ghi lại thông báo lỗi); chưa có thông báo khi chi thất bại và chưa có màn học viên tự cập nhật tài khoản bị ngân hàng từ chối.
- **Trình duyệt/thiết bị:** Chrome, Edge, Safari desktop; Android Chrome; màn nhỏ. Safari iOS nộp bài thi bị đứng: **đã quyết định không vá trên web** (hết khi làm trên app native).
- Gia sư AI: kho vector thiếu bài 23, 2284, 2285, 2286, 2288 → Gia sư báo "không có" — đã chấp nhận.

### B. Hiệu suất
- Đã đo k6 (báo cáo `docs/perf/DO_TAI_K6_LAN_B_20261128.md`). Còn: sửa chỗ nghẽn nếu muốn cải thiện thêm số đo trước khi báo cáo; lồng tiếng: bước ghép âm thanh/đo độ dài MP3 do **bạn của chủ dự án** đảm nhiệm (nghẽn ~6,9 file/s trên 2 vCPU).

### C. Hạ tầng và quan sát — còn lại
- **Bucket B2 riêng tư** để chép sao lưu ra ngoài máy (bucket media hiện công khai nên không dùng).
- Chưa có exporter MySQL/Redis/AI cho Prometheus; ghi kết quả thử báo động Down/Up của UptimeRobot; xoá dòng `8443:443` trong compose sau vài ngày ổn.
- Nhiều node chạy backend cần: broker STOMP chung (hiện `enableSimpleBroker` trong bộ nhớ), kho chung cho `/tmp/lms-processing` của AI worker, MySQL/Redis tách máy — chỉ ghi vào báo cáo.

### D. Diễn tập sự cố còn thiếu
- Thử hết RAM/OOM, khởi động lại giữa job lồng tiếng, email Gmail chạm giới hạn, mất kết nối B2, đăng nhập khi Redis tắt (chức năng cần đăng nhập vẫn lỗi lúc Redis tắt); webhook PayOS trùng/mất/chậm; hết quota Gemini/Groq/Azure (thông báo rõ ràng), **hết credit Azure for Students (100 USD)**; ngưỡng cảnh báo chi tiêu AI; nhiều thí sinh thi cùng lúc (tải Gemini Vision).

### E. Bảo mật còn lại
- Thêm quét tự động (gitleaks) vào CI; rà IDOR bằng tay các nhóm còn lại (endpoint chỉ `isAuthenticated()` mà không kiểm chủ sở hữu/ghi danh — đã rà xong flashcard/học liệu Official/kế hoạch học); quét ZAP; xác nhận xác thực 2 lớp mọi tài khoản; nâng Next.js 15.5.29 (CRITICAL, chủ dự án nâng ở máy cá nhân); nâng Spring Boot/Tika (66 lỗ HIGH/CRITICAL thư viện, bản nâng cất trong stash của `be-work`) **để sau khi nộp**. Chi tiết `docs/perf/RA_SOAT_BAO_MAT_20261126.md`.

### G. Việc nhỏ để dành — làm lần cuối trước ngày báo cáo hội đồng (không ảnh hưởng hoạt động web)
1. B2 riêng tư (mục C) · 2. test chuyên sâu (mục A) · 3. **điều tra điểm 0.00** ở các lượt thi thử 96–100 (liên quan cả bài thi mobile) · 4. **i18n:** chữ panel chính sách, công nợ, chi PayOS, **quy định giám sát thi (9 khoá mới đã có đủ 4 ngôn ngữ)** → rà phần panel còn lại vào 4 file vi/en/ja/zh · 5. diễn tập sự cố (D) · 6. bảo mật còn lại (E) · 7. exporter + UptimeRobot + dòng 8443 (C).
8. **Web — giọng đọc flashcard không dừng khi bấm mũi tên quay lại** (lỗi giống đã sửa ở mobile): dừng `speechSynthesis` khi rời trang/chấm điểm thẻ.
9. **Đưa các bản vá BE từ `feat/additional-features` vào `develop`** (cần chủ dự án xác nhận merge): quảng bá hết hạn (`existsOpen`), quyền flashcard/học liệu/kế hoạch học, Google không ghi đè, scheme `exps`.
10. Commit file kế hoạch này và các tệp `docs/` mới nếu chưa commit.
11. **Web — lớp phủ giám sát thi (30/11): chờ chủ dự án test thật trên Vercel.** Lớp phủ chạy trên engine MediaPipe của `develop` (Proctoring v2), nên CHỈ hiện khi bản build bật `NEXT_PUBLIC_PROCTORING_VISION=on` và trình duyệt chạy được (chế độ v2). Khung mặt/viền mắt + tròng mắt/viền môi/khung quanh điện thoại-sách đổi xanh → vàng → đỏ, nhãn gắn ngay trên bộ phận. Cần báo lại: độ giật trên điện thoại/máy yếu, đỏ có lên đúng lúc engine leo thang không, nhãn có che mặt quá không. Mốc thời gian lấy từ `fe/lib/proctoring/vision/config.ts`; máy trạng thái màu ở `fe/lib/proctoring/vision/levels.ts`.

---

## 3. MOBILE (React Native/Expo, repo `urglydog/ailms-mobile`, `/var/lms/mobile`, push thẳng `main`)

**Hiện trạng 28/11:** mọi chức năng học viên trên mobile **đã xong và test đạt trên iPhone, trừ một việc: video YouTube phát có tiếng nhưng chưa lên hình.** Chỉ vai trò Học viên; test bằng Expo Go + tunnel; không làm i18n (demo chính ở web; điểm nổi bật mobile = ôn flashcard offline).

| # | Việc còn lại | Ghi chú |
|---|---|---|
| 1 | **Video YouTube chưa lên hình** | Âm thanh/tiến độ chạy, hình không dựng. Đã thử: UA Safari/Chrome di động, đợi khung có kích thước thật, `baseUrl` = domain web. Phương án tiếp: **B** trang tĩnh `youtube-player.html` trong `fe/public` rồi WebView mở từ domain web; **C** `react-native-youtube-iframe`. Chờ chủ dự án chọn/gửi chữ chẩn đoán `YT WxH sN` (chỉ hiện khi chạy dev) |
| 2 | **Test trên Android** | Chưa test lần nào (toàn bộ test trên iPhone) |
| 3 | **Test còn lại của thi giám sát (6 cải tiến 28/11)** | Đã test đạt trên iPhone: quy định + đồng ý + kiểm tra camera, banner cảnh báo khi thi, thanh % tải video giám sát. **Chưa kiểm:** giữ sáng màn hình, tự tải lại video sau khi đóng app giữa chừng, phát hiện chụp màn hình (`SCREENSHOT`, iOS) / chặn (Android). Thiết bị không hỗ trợ thì bỏ qua êm |
| 4 | Còn nhỏ (để sau): reset mật khẩu qua link email, hồ sơ công khai đủ 3 tab, xuất PDF đề quiz, kéo-thả vị trí phụ đề, biểu tượng "có tài liệu đính kèm", kệ khóa theo danh mục ở trang chủ | Ưu tiên thấp |
| 5 | **Hoãn:** live session native (LiveKit, cần EAS dev client — hiện mở phòng live bằng trình duyệt); push notification (Expo Go không nhận remote push, BE chưa có bảng lưu token — tạm làm mới thông báo mỗi 30 giây); chia sẻ mobile | Ngoài phạm vi |

**Đã xong 28/11 (mobile + web):** banner flashcard không còn báo "chưa đồng bộ" sau mỗi thẻ khi có mạng; lượt ôn offline tự gửi lên mỗi 15 giây khi có mạng (vẫn giữ nút gửi thủ công); web: lịch sử bài thi chỉ hiện 5 lượt gần nhất, mới nhất lên đầu, có xem thêm/thu gọn. Thẻ "Chưa rõ khóa học" ở màn offline là bộ cá nhân/bộ lưu lúc offline — chấp nhận.

**Đã code 03/12, CHỜ TEST trên Expo Go (mobile `9baaf80`, `82a284c`):** thi giám sát giống web (mống mắt, môi/giọng nói, điện thoại/sách, lớp phủ, video ghép màn hình bài thi + khuôn mặt; tự chuyển về cách quay cũ nếu WebView không chạy được); ghi chú theo mốc thời gian; gợi ý câu hỏi Gia sư; Hỏi đáp theo luồng + câu trả lời hay nhất; mục tiêu/yêu cầu khoá, đếm ngược ưu đãi, chia sẻ; tách khuyến mãi/mã/gói khi thanh toán; chuyển vào yêu thích; hàng Tiếp tục học + "Vì bạn đã xem"; tab + lọc yêu cầu hoàn tiền; lịch sử thi 5 lượt; tua tới đoạn chưa lồng tiếng thì phát tiếng gốc. Trước khi test: `npx expo install react-native-view-shot`; chạy lint + `tsc` ở máy local.

Giới hạn đã biết (ghi vào tài liệu): BE không chống trùng lượt ôn flashcard nên nếu mất mạng đúng lúc server vừa xử lý thì một lượt có thể bị tính hai lần (hiếm); giờ ôn tiếp theo tính theo giờ server lúc đồng bộ; một số kiểm tra giám sát (chặn/phát hiện chụp màn hình) phụ thuộc hệ điều hành. Nút bánh răng xanh là công cụ dev của Expo Go, biến mất ở bản build thật.

---

## 4. TÀI LIỆU — 2 tuần cuối (chủ dự án chưa nêu loại cụ thể; đề xuất)

- **Báo cáo khóa luận / NCKH:** kiến trúc, quy trình lồng tiếng, kết quả đo hiệu năng và chi phí AI (số đo thật đã có: lồng tiếng ≈ 54.000đ/bài → ≈ 1.300–1.700đ/10 phút; mindmap 633đ → ~170–200đ; hạ mức suy nghĩ), thiết kế thanh toán/hoàn tiền/chi trả/hóa đơn, bảo mật 9 lớp.
- **Tài liệu kiến trúc và triển khai:** sơ đồ hệ thống, sơ đồ triển khai Hetzner, phương án cân bằng tải (kết quả mục 2C), cấu hình môi trường (không kèm bí mật).
- **Hướng dẫn sử dụng** theo vai trò (học viên, giảng viên, admin) và **runbook vận hành**: sao lưu/khôi phục, xoay khóa, xử lý sự cố (hết quota AI, PayOS ngừng, đĩa đầy), danh sách cảnh báo.
- **Bảng kết quả kiểm thử:** từ mục 2A/2D.
- Slide/demo bảo vệ (nếu cần); tài liệu NCKH nằm ở `ai-worker/NCKH/`.

---

## 5. QUY TRÌNH & GHI CHÚ

- **Làm việc trên nhánh `feat/additional-features`** (BE/FE/ai-worker); **BE chạy thật bằng image `lms-backend:prod`** (jar build sẵn): sửa code/`git pull` trong `/var/lms/be` KHÔNG làm đổi bản đang chạy — phát hành theo `docs/perf/QUY_TRINH_PHAT_HANH_BACKEND.md` (build trong **một** worktree dùng lại `/home/dev-thien/work/be-work`, xóa `target/` sau khi xong, kiểm `df -h /`). Trước khi push/phát hành BE: `mvn clean verify` đầy đủ; có migration → sao lưu DB trước, thử trên bản sao dữ liệu thật với `ddl-auto=validate`. **Bật lại dịch vụ chỉ bằng danh sách cụ thể** (`docker compose up -d --no-build mysql redis backend caddy ai-api ai-worker ai-beat adminer mailpit`), `frontend` đã đặt profile riêng; container AI nạp lại `.env` bằng `docker compose up -d --force-recreate --no-deps ai-api ai-worker ai-beat` (không `down`/`-v`). Code AI vẫn mount từ `../ai-worker` nên sau khi sửa phải tạo lại container.
- **FE chỉ chạy trên Vercel**; trên server chỉ chạy `npm run lint` + `npx tsc --noEmit`; không `npm install`/build; kiểm git identity trước khi commit.
- **API công khai** phải đủ 9 lớp bảo vệ (danh sách trắng đầu vào, không ghép chuỗi vào SQL/Redis, phản hồi cố định, giới hạn bộ nhớ, rate limit từ chối-khi-lỗi, công tắc tắt khẩn cấp, handler nhỏ, test âm tính, rà Jackson/Tomcat).
- **Lỗi/khoảng trống đã biết, chấp nhận hoặc để sau khóa luận:** quyết định không vá Safari iOS trên web; Gia sư AI chỉ tìm theo bài và nói "không có" nếu thiếu dữ liệu; giải thích đáp án quiz giữ ngắn và theo ngôn ngữ bộ quiz; 3 `catch JsonProcessingException` im lặng ở `MaterialGenerationService`; `discovery.py` tự mở `httpx.AsyncClient`; điểm các lượt thi thử 96–100 đều 0.00 (chưa điều tra); tác vụ xóa thông báo đã đọc >90 ngày của ai-worker chưa lập trình; Gia sư hỏi đáp, giám sát thi (khung hình) và kế hoạch học chưa đo chất lượng ở mức suy nghĩ mới; chưa đo chi phí Gemini Live và Google Search grounding; HOÃN: chia sẻ D6/D7 (đếm lượt xem, link ngắn — API công khai cần 9 lớp), quảng bá E (boost tìm kiếm, quy kết click, chiến dịch email), dark theme thật, chia sẻ mobile.
- Ý tưởng bảo mật dữ liệu (sau khóa luận): nhận diện truy xuất lượng dữ liệu lớn → AI cảnh báo admin.
