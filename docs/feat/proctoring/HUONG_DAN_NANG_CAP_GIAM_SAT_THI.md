# Hướng dẫn triển khai: Nâng cấp giám sát thi (Proctoring v2)

> Ngày soạn: 29/11/2026. Người đọc: AI hoặc lập trình viên trực tiếp triển khai.
> Phạm vi đợt này: **web** (repo `project/fe` và `project/be`). App mobile chuyển sang **giai đoạn 2** (mục 9).
> Cơ sở viết: đã đọc mã nguồn giám sát hiện tại trên nhánh `develop` (be, fe ngày 29/11/2026), cấu hình server
> (đo ngày 25/11/2026), và mã nguồn các repo tham khảo ở mục 10.

> File này có **bản giống hệt** ở cả hai repo: `ailms-web-client/docs/feat/proctoring/` và
> `ailms-backend/docs/feat/proctoring/`. Sửa ở đâu thì cập nhật bản còn lại.

---

## Bối cảnh (dành cho người/AI chưa tham gia thảo luận)

- **Dự án**: AI-Powered LMS — khoá luận tốt nghiệp. Gồm 4 repo trên GitHub (tổ chức `urglydog`):
  `ailms-web-client` (Next.js, thư mục local `project/fe`), `ailms-backend` (Spring Boot, Java 17, MySQL 8, `project/be`),
  ai-worker (FastAPI + Celery, `project/ai-worker`), app mobile Expo (`project/ailms-mobile`).
- **Tính năng liên quan**: "bài thi có giám sát" — quiz có cờ `Quiz.isProctored = true`. Khi làm bài, học viên phải mở
  webcam + micro, bật toàn màn hình; hệ thống ghi nhận vi phạm (`quiz_attempt_violations`), quay video bằng chứng,
  và lúc nộp bài AI chấm mức rủi ro. Giảng viên xem lại ở trang "Giám sát" của khoá học.
- **Mục tiêu đợt này** (chủ dự án đã chốt ngày 29/11/2026):
  1. Bắt được **ánh mắt (mống mắt)** ngay trên trình duyệt thay vì phải hỏi Gemini.
  2. Phát hiện **điện thoại, sách** trong khung hình.
  3. Phát hiện **nói chuyện** bằng khẩu hình miệng kết hợp micro.
  4. **Chống thi hộ**: đăng ký khuôn mặt 1 lần, các lần thi sau so khớp.
  5. Không làm server nặng thêm (server rất yếu, xem mục 2), chịu được nhiều người thi cùng lúc.
- **Các phương án đã cân nhắc và loại bỏ** (đừng đề xuất lại):
  - Chạy YOLO (ultralytics) hoặc DeepFace trên server Python → loại vì cần torch/TensorFlow, server chỉ còn ~1 GB RAM trống.
  - Dùng avatar hồ sơ làm ảnh gốc → loại vì avatar thường không phải ảnh mặt thật (avatar mặc định là dicebear).
  - Chỉ so khớp trong cùng 1 bài thi → loại vì không bắt được người thi hộ ngay từ đầu.
  - Tích hợp nguyên khối một repo "proctoring" có sẵn → loại vì các repo đó ít bảo trì, dùng thư viện cũ, có repo không có giấy phép.
- **Đợt này chỉ làm web.** App Android (APK) làm sau, xem mục 9.

---

## Repo cần clone

### Repo dự án (bắt buộc)

```powershell
git clone https://github.com/urglydog/ailms-web-client.git fe
git clone https://github.com/urglydog/ailms-backend.git be
```
Trong mỗi repo: `git fetch origin` rồi `git checkout -b feat/proctoring-v2 origin/develop`.
(ai-worker và mobile **không cần** clone cho đợt này. Nếu cần đọc prompt Gemini hiện có thì xem
`ai-worker/app/api/proctoring.py` — đã tóm tắt ở mục 1.)

### Repo tham khảo (chỉ để ĐỌC, clone vào thư mục riêng ngoài dự án, không copy vào dự án)

```powershell
mkdir ..\proctoring-refs; cd ..\proctoring-refs
# Bắt buộc đọc: thư viện chính
git clone --depth 1 https://github.com/vladmandic/human.git
git clone --depth 1 --filter=blob:none --sparse https://github.com/google-ai-edge/mediapipe.git
cd mediapipe; git sparse-checkout set mediapipe/tasks/web/vision/face_landmarker mediapipe/tasks/web/vision/object_detector; cd ..
# Nên đọc: ý tưởng thuật toán
git clone --depth 1 https://github.com/vardanagarwal/Proctoring-AI.git
git clone --depth 1 https://github.com/aungkhantmyat/The-Online-Exam-Proctor.git
```

Đọc gì trong từng repo:
| Repo | File cần đọc | Mục đích |
|---|---|---|
| mediapipe | `mediapipe/tasks/web/vision/face_landmarker/face_landmarker.ts`, `face_landmarker_result.d.ts`, `face_landmarks_connections.ts`; `object_detector/object_detector.ts` | Tuỳ chọn khởi tạo, cấu trúc kết quả, chỉ số landmark mống mắt |
| human | `src/config.ts`, `src/face/` (description, antispoof, liveness), `src/face/match.ts` (hàm similarity), thư mục `demo/` | Cách bật riêng các model cần dùng, tính độ tương đồng embedding |
| Proctoring-AI | `mouth_opening_detector.py`, `head_pose_estimation.py`, `person_and_phone.py` | Ý tưởng baseline cá nhân cho miệng, head pose; ID lớp COCO |
| The-Online-Exam-Proctor | `utils.py` các hàm `headMovmentDetection`, `electronicDevicesDetection`, lớp nhận diện khuôn mặt | Ý tưởng. **Repo không có giấy phép — không sao chép mã.** |

Không cần clone `ultralytics` và `deepface` (không dùng đợt này); thông tin tham khảo đã tóm tắt ở mục 10.

---

## 0. Đọc trước khi làm

1. Đọc `AGENTS.md` / `CLAUDE.md` của repo nếu có, và tuân thủ quy tắc chung (TDD, không commit secret...).
2. Tạo nhánh mới từ `develop` trong **cả hai** repo: `git checkout -b feat/proctoring-v2 origin/develop`.
3. Không sửa `project/ai-worker` trong đợt này, trừ khi được ghi rõ ở dưới.
4. Mỗi phase ở mục 8 làm xong phải chạy test rồi mới sang phase sau. Không gộp tất cả vào một commit.
5. Khi có số liệu chưa chắc (phiên bản gói, tên blendshape, ngưỡng), **đo hoặc in ra để xác minh**, không tự bịa.

---

## 1. Hiện trạng (đã xác minh trong code)

| Thành phần | File | Đang làm gì |
|---|---|---|
| Nhận diện mặt ở trình duyệt | `fe/app/(student)/exam/[quizId]/page.tsx` (~1.700 dòng) | `@vladmandic/face-api`: TinyFaceDetector + 68 điểm mốc, quét mỗi 2 giây (`detectInterval`). Phát hiện `NO_FACE`, `MULTIPLE_FACES`, `HEAD_TURNED` (hàm `estimateHeadPose`, hiệu chỉnh baseline 5 mẫu đầu, ngưỡng `HEAD_POSE_YAW_THRESHOLD=0.28`, `HEAD_POSE_PITCH_THRESHOLD=0.22`). Model nằm ở `fe/public/models`. |
| Leo thang lên Gemini | cùng file, `sendProctorFrame` | 3 lần bất thường liên tiếp → gửi 1 khung hình (throttle 15s). Thêm chu kỳ gửi ngẫu nhiên 30–60s. |
| Gemini Vision | `ai-worker/app/api/proctoring.py` `/analyze-frame` | Đếm người + đánh giá hướng nhìn định tính → BE ghi `NO_FACE`/`MULTIPLE_FACES`/`GAZE_AWAY`. |
| Chấm rủi ro | `/assess-risk`, gọi từ `QuizService.assessRisk` | Lúc nộp bài, Gemini đọc số đếm vi phạm → `LOW/MEDIUM/HIGH`. |
| Tín hiệu hành vi | `page.tsx` | `TAB_SWITCH`, `WINDOW_BLUR`, `FULLSCREEN_EXIT`, `DEVTOOLS_OPEN`, `COPY_PASTE_BLOCKED`, `SCREENSHOT`, `IDLE_TOO_LONG`, `AUDIO_VOICE_DETECTED` (AnalyserNode đo âm lượng mic). |
| Ghi vi phạm | `QuizService.recordViolation` (khoá `PESSIMISTIC_WRITE`) | Lưu `quiz_attempt_violations` (migration `V128`), tự nộp bài khi vượt `maxViolations`. **Không có whitelist `type`** ở BE (chỉ giới hạn độ dài cột 30). |
| Video bằng chứng | FE MediaRecorder (màn hình + webcam) | Upload lúc nộp bài; giảng viên xem lại trong `fe/app/instructor/proctoring/attempts/[attemptId]/page.tsx`. |
| Màn quy định trước khi thi | `page.tsx` (`rulesAccepted`, khoảng dòng 1290–1430) | Checkbox xác nhận đã đọc quy định. |

**Điểm yếu cần khắc phục:**
1. face-api không có điểm mốc mống mắt → không đo được ánh mắt tại chỗ, phải gọi Gemini.
2. Không phát hiện điện thoại, sách.
3. Không xác minh danh tính → có thể thi hộ.
4. Không phát hiện nói chuyện bằng khẩu hình miệng (chỉ có âm lượng mic).
5. `@vladmandic/face-api` đã ngừng phát triển (tác giả chuyển sang `@vladmandic/human`).

---

## 2. Ràng buộc server → quyết định kiến trúc

Server production (Ubuntu 22.04, **2 nhân CPU, 3,7 GB RAM, RAM trống chỉ ~0,6–1,1 GB, đang dùng swap, không GPU**, ổ trống 6–12 GB). Frontend chạy trên **Vercel**.

Hệ quả:
- **KHÔNG** cài YOLO/ultralytics (kéo torch ~2 GB) và **KHÔNG** cài DeepFace (kéo TensorFlow) lên server. Chạy thường trực sẽ gây hết RAM/OOM.
- **Toàn bộ phân tích thị giác mới chạy trên trình duyệt của học viên** (WebAssembly/WebGL). Server chỉ làm việc nhẹ: lưu vector đặc trưng khuôn mặt, tính cosine similarity (vài nghìn phép nhân), ghi vi phạm, gọi Gemini như hiện nay.
- Không thêm container, không thêm RAM trên server.

| Nhu cầu | Thư viện chọn | Chạy ở | Thay cho phương án ban đầu |
|---|---|---|---|
| Mống mắt, hướng nhìn, quay đầu, khẩu hình miệng | **MediaPipe Face Landmarker** (`@mediapipe/tasks-vision`, Apache-2.0) | Trình duyệt | thay face-api |
| Điện thoại, sách | **MediaPipe Object Detector** (cùng gói, model EfficientDet-Lite0 train trên COCO, có lớp `cell phone`, `book`) | Trình duyệt | thay YOLO server |
| Xác minh danh tính + chống giả mặt | **Human** (`@vladmandic/human`, MIT): face description (embedding), antispoof, liveness | Trình duyệt tính embedding; **BE so khớp** | thay DeepFace server |

Ghi chú để đưa vào báo cáo: kiến trúc *edge AI* (xử lý tại thiết bị người dùng) giảm tải server, không gửi luồng video liên tục, tốt cho quyền riêng tư. Hạn chế: kết quả tính ở client có thể bị can thiệp → giảm thiểu ở mục 6.5.

---

## 3. Phụ thuộc cần thêm (fe)

```powershell
npm install @mediapipe/tasks-vision @vladmandic/human
```

- **Ghim phiên bản chính xác** (không dùng `^`) theo bản mới nhất ổn định tại thời điểm cài; ghi phiên bản vào mô tả PR.
- Sau khi phase 5 hoàn tất và không còn chỗ nào import face-api: `npm uninstall @vladmandic/face-api` và xoá các file `fe/public/models/*` của face-api (chỉ xoá khi đã grep chắc chắn không còn dùng).
- **Tự host model và wasm** trên Vercel, không phụ thuộc CDN lúc thi:
  - `fe/public/mediapipe/wasm/` ← copy thư mục `node_modules/@mediapipe/tasks-vision/wasm`.
  - `fe/public/mediapipe/models/face_landmarker.task` và `efficientdet_lite0.tflite` (int8) ← tải từ trang model chính thức của MediaPipe (link trong tài liệu Face Landmarker / Object Detector). Ghi kích thước file thật vào PR.
  - `fe/public/human/models/` ← chỉ copy các model Human thật sự dùng (face detector, description, antispoof, liveness) từ `node_modules/@vladmandic/human/models`.
  - Thêm script `fe/scripts/copy-vision-assets.mjs` (chạy trong `postinstall` hoặc thủ công) để copy wasm, tránh commit nhầm phiên bản lệch.
- Đảm bảo các file trên được cache dài hạn (header `Cache-Control: public, max-age=31536000, immutable` qua `next.config` `headers()` cho đường dẫn `/mediapipe/*`, `/human/*`).

---

## 4. Thiết kế module phía FE

`page.tsx` đã quá dài. **Tách logic thị giác ra module riêng**, `page.tsx` chỉ gọi hook.

```
fe/lib/proctoring/
  vision/
    loadVision.ts          // khởi tạo FaceLandmarker + ObjectDetector (singleton, GPU → fallback CPU)
    loadHuman.ts           // khởi tạo Human chỉ với face.description/antispoof/liveness
    headPose.ts            // yaw/pitch/roll từ facialTransformationMatrixes  (HÀM THUẦN)
    gaze.ts                // tỉ lệ vị trí mống mắt + blendshape eyeLook*      (HÀM THUẦN)
    mouth.ts               // bộ phát hiện "đang nói" theo cửa sổ thời gian      (HÀM THUẦN)
    objects.ts             // lọc kết quả detector: cell phone / book            (HÀM THUẦN)
    fusion.ts              // kết hợp miệng + mic → loại vi phạm                 (HÀM THUẦN)
    calibration.ts         // gom baseline 10 giây đầu                            (HÀM THUẦN)
    *.test.ts              // vitest cho từng hàm thuần
fe/hooks/
  useProctoringVision.ts   // vòng lặp khung hình, gọi các hàm trên, phát sự kiện vi phạm
  useFaceIdentity.ts       // đăng ký khuôn mặt + kiểm tra định kỳ
```

Quy tắc: mọi ngưỡng đặt trong `fe/lib/proctoring/vision/config.ts` (một object `PROCTORING_THRESHOLDS`), không rải số cứng.

### 4.1 Vòng lặp khung hình (`useProctoringVision`)

- Dùng `FaceLandmarker` ở `runningMode: 'VIDEO'`, gọi `detectForVideo(video, performance.now())`.
- Tùy chọn: `numFaces: 2` (để biết có >1 người), `outputFaceBlendshapes: true`, `outputFacialTransformationMatrixes: true`, `delegate: 'GPU'` (bắt lỗi → tạo lại với `'CPU'`).
- Nhịp: Face Landmarker **~5 khung/giây** (throttle bằng `requestVideoFrameCallback`, fallback `requestAnimationFrame` + so thời gian). Object Detector **mỗi 3 giây**. Human (danh tính) **mỗi 60 giây** + lúc bắt đầu.
- Tự hạ nhịp: nếu thời gian xử lý trung bình 1 khung > 120 ms trong 10 giây → giảm Face Landmarker còn 2 khung/giây. Ghi `console.info` để debug.
- Dừng hoàn toàn khi tab ẩn (`document.hidden`) — việc rời tab đã được ghi bằng `TAB_SWITCH`.
- Mọi lỗi trong từng bộ phát hiện **cô lập try/catch riêng và fail-open** (giữ đúng bài học trong code hiện tại: lỗi head-pose từng nuốt mất cảnh báo NO_FACE).
- Giữ nguyên cơ chế **leo thang Gemini**: bất thường liên tiếp → `sendProctorFrame(15_000)`; chu kỳ ngẫu nhiên 30–60s giữ lại nhưng **giãn thành 60–120s** vì đã có đo ánh mắt tại chỗ (giảm số lần gọi Gemini).

### 4.2 Đếm người / không thấy mặt
- `faceLandmarks.length === 0` liên tục ≥ 3 giây → `NO_FACE`.
- `faceLandmarks.length >= 2` liên tục ≥ 2 giây → `MULTIPLE_FACES`.

### 4.3 Quay đầu (`headPose.ts`)
- Lấy ma trận 4x4 từ `facialTransformationMatrixes[0].data` (mảng 16 số, **kiểm tra thứ tự row/column-major bằng test với ảnh nhìn thẳng / quay trái**), trích yaw/pitch/roll (độ).
- Giữ cơ chế baseline cá nhân hiện có: 10 giây đầu gom mẫu, sau đó so độ lệch.
- Ngưỡng khởi điểm (cần hiệu chỉnh bằng thử nghiệm thực tế, ghi kết quả vào PR): |Δyaw| > 25°, |Δpitch| > 20°, duy trì ≥ 2 giây → `HEAD_TURNED`.

### 4.4 Ánh mắt / mống mắt (`gaze.ts`)
- Landmark 478 điểm: điểm 468–472 là mống mắt một bên, 473–477 là bên kia (tâm là 468 và 473). Khoé mắt dùng các chỉ số 33/133 và 362/263; mí trên/dưới 159/145 và 386/374. **Viết test xác minh bên trái/phải** vì ảnh webcam thường bị lật gương.
- Tín hiệu 1 (hình học): tỉ lệ ngang `h = (iris.x − cornerInner.x) / (cornerOuter.x − cornerInner.x)` và tỉ lệ dọc tương tự, lấy trung bình hai mắt.
- Tín hiệu 2 (blendshape): `eyeLookInLeft/Right`, `eyeLookOutLeft/Right`, `eyeLookUpLeft/Right`, `eyeLookDownLeft/Right`. **Khi khởi tạo, in danh sách `categoryName` thật một lần (chế độ dev) để xác nhận tên**.
- So với baseline 10 giây đầu. Lệch vượt ngưỡng liên tục ≥ 3 giây (khi đầu KHÔNG quay — tránh đếm trùng với HEAD_TURNED) → `EYE_GAZE_AWAY`. Nhìn xuống kéo dài (thường là điện thoại/tài liệu trên bàn) ghi chú trong `detail`.
- Bỏ qua các khung đang chớp mắt (`eyeBlinkLeft/Right` cao) để tránh báo nhầm.

### 4.5 Khẩu hình miệng + micro (`mouth.ts`, `fusion.ts`)
- Chuỗi thời gian `openness = jawOpen` (blendshape; **xác nhận tên** như mục 4.4), có thể kết hợp khoảng cách môi trong 13–14 chia cho chiều cao mặt để ổn định.
- **"Đang mấp máy môi"**: trong cửa sổ trượt 3 giây, số lần `openness` cắt qua ngưỡng giữa (dao động lên xuống) ≥ 4 **và** biên độ > ngưỡng. Một lần há miệng đơn lẻ (ngáp) KHÔNG tính vì không dao động.
- Mic: tái sử dụng AnalyserNode hiện có trong `page.tsx`; tách thành hàm `isVoiceActive()` trả về boolean theo cửa sổ 3 giây (giữ ngưỡng đang dùng).
- Bảng kết hợp (`fusion.ts`):

| Môi mấp máy | Có giọng nói | Kết quả |
|---|---|---|
| có | có | `TALKING_DETECTED` (rủi ro cao) |
| có | không | `LIP_MOVEMENT` (rủi ro thấp: đọc thầm/nói rất nhỏ) |
| không | có | `AUDIO_VOICE_DETECTED` (giữ loại cũ), `detail` = "Có giọng nói nhưng học viên không mấp máy môi — có thể người khác trong phòng" |
| không | không | bình thường |

- Throttle: mỗi loại tối đa 1 vi phạm / 20 giây để không spam.

### 4.6 Điện thoại, sách (`objects.ts`)
- `ObjectDetector` với `scoreThreshold: 0.5`, `categoryAllowlist: ['cell phone', 'book']`, `maxResults: 3`, `runningMode: 'VIDEO'`.
- Phải xuất hiện **2 lần quét liên tiếp** (≈6 giây) mới ghi `PHONE_DETECTED` / `BOOK_DETECTED`; `detail` ghi độ tin cậy cao nhất.
- Khi ghi vi phạm này, gọi luôn `sendProctorFrame(0)` để Gemini xác nhận lại và lưu lý do (tận dụng đường có sẵn) — hoặc chỉ cần mốc thời gian vì đã có video bằng chứng. Chọn cách 1 nếu số gọi Gemini còn trong hạn mức.

### 4.7 Hiển thị cho học viên
- Giữ ô trạng thái camera hiện có (`faceStatus`), mở rộng union type thêm `EYE_AWAY`, `TALKING`, `OBJECT`, `IDENTITY`.
- Thêm key i18n tương ứng vào **cả 4 file** `fe/messages/{vi,en,ja,zh}.json`.

---

## 5. Xác minh danh tính (chống thi hộ)

**Đã chốt với chủ dự án:** chụp đăng ký **một lần** ở lần thi giám sát đầu tiên, các lần sau so khớp với ảnh gốc này. **Không lưu ảnh**, chỉ lưu vector đặc trưng (embedding).

### 5.1 Luồng
1. Vào màn quy định của bài thi `isProctored`. FE gọi `GET /api/v1/proctoring/face-profile/me`.
2. **Chưa có hồ sơ** → hiển thị bước "Đăng ký khuôn mặt":
   - Checkbox đồng ý riêng (tách khỏi checkbox quy định), nội dung: thu thập dữ liệu sinh trắc học khuôn mặt dưới dạng vector số, chỉ dùng để xác minh khi thi, có thể yêu cầu xoá bất cứ lúc nào (theo Nghị định 13/2023/NĐ-CP về bảo vệ dữ liệu cá nhân).
   - Human chụp 3 khung hình trong ~3 giây; yêu cầu: đúng 1 mặt, antispoof đạt, liveness đạt, mặt nhìn thẳng. Lấy embedding trung bình của 3 khung.
   - `POST /api/v1/proctoring/face-profile` gửi embedding.
3. **Đã có hồ sơ** → lúc bấm bắt đầu thi: chụp 1 lần, gửi `POST /api/v1/quizzes/attempts/{attemptId}/face-check`. Không khớp → ghi `IDENTITY_MISMATCH` và hiển thị cảnh báo (không chặn cứng, giảng viên quyết định qua video).
4. Trong lúc thi: `useFaceIdentity` gọi face-check **mỗi 60 giây** và ngay sau khi kết thúc một đợt `NO_FACE` (người quay lại có thể là người khác).
5. Trang hồ sơ học viên: thêm nút "Xoá dữ liệu khuôn mặt" → `DELETE /api/v1/proctoring/face-profile/me`.

### 5.2 Backend (`project/be`)

**Migration** `src/main/resources/db/migration/V179__user_face_profiles.sql` (kiểm tra lại số V lớn nhất trên `develop` trước khi tạo; hiện là `V178`):

```sql
CREATE TABLE user_face_profiles (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id       BIGINT       NOT NULL,
    embedding     MEDIUMTEXT   NOT NULL,   -- JSON mảng float, đã chuẩn hoá L2
    dimension     INT          NOT NULL,
    model_name    VARCHAR(50)  NOT NULL,   -- vd "human-faceres" + phiên bản, để vô hiệu khi đổi model
    consent_at    DATETIME(6)  NOT NULL,
    created_at    DATETIME(6)  NOT NULL,
    updated_at    DATETIME(6)  NOT NULL,
    CONSTRAINT uk_user_face_profiles_user UNIQUE (user_id),
    CONSTRAINT fk_user_face_profiles_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
);
```
(Kiểm tra tên bảng `users` và kiểu cột thời gian theo `BaseEntity` hiện có; `ddl-auto: validate` nên entity phải khớp từng cột.)

**Entity / repo / service / controller** trong package `com.lms.material` (cùng chỗ với proctoring hiện có), theo `lms-backend-rules`:
- `UserFaceProfile` (entity), `UserFaceProfileRepository`.
- `FaceIdentityService`:
  - `enroll(email, req)`: validate `consent == true`, `dimension` khớp độ dài mảng, mọi phần tử hữu hạn, chuẩn L2 ≈ 1 (sai số 1e-3, nếu không thì tự chuẩn hoá), dimension trong whitelist cấu hình. Upsert theo user.
  - `check(email, attemptId, req)`: kiểm tra ownership attempt (giống `analyzeProctorFrame`), attempt `IN_PROGRESS`, quiz `isProctored`. Tính **cosine similarity** với embedding đã lưu. `similarity < proctoring.face.min-similarity` → gọi `quizService.recordViolation(... "IDENTITY_MISMATCH", "Độ tương đồng khuôn mặt 0.xx, dưới ngưỡng" ...)`. `req.antispoofScore` hoặc `req.liveScore` dưới ngưỡng → `SPOOF_DETECTED`. Không có hồ sơ → trả `enrolled=false`, không ghi vi phạm.
  - `delete(email)`.
- Endpoint:
  - `GET    /api/v1/proctoring/face-profile/me` → `{ enrolled, modelName, enrolledAt }` (không trả embedding).
  - `POST   /api/v1/proctoring/face-profile` → body `{ embedding: number[], dimension, modelName, consent: true }`.
  - `DELETE /api/v1/proctoring/face-profile/me`.
  - `POST   /api/v1/quizzes/attempts/{attemptId}/face-check` → body `{ embedding, modelName, antispoofScore, liveScore, clientOffsetSec }` → `{ similarity, matched, flagged, violationCount, maxViolations, shouldAutoSubmit }`.
- Cấu hình `application.yml`: `proctoring.face.min-similarity`, `proctoring.face.min-antispoof`, `proctoring.face.min-live`, `proctoring.face.allowed-dimensions`. **Ngưỡng ban đầu lấy theo tài liệu Human, sau đó hiệu chỉnh** bằng thử nghiệm với 2 thành viên nhóm (cùng người / khác người, đủ sáng / thiếu sáng) và ghi bảng kết quả vào PR.
- Rate limit `face-check`: tối đa 1 lần / 20 giây / attempt (trả 429 nếu vượt), tránh spam.
- `modelName` khác với hồ sơ đã lưu → trả `enrolled=false, reason=MODEL_CHANGED` để FE yêu cầu đăng ký lại.

### 5.3 Ánh xạ nhãn vi phạm mới

Thêm các loại sau ở **mọi** nơi đang liệt kê loại vi phạm:

| type | Nhãn tiếng Việt |
|---|---|
| `EYE_GAZE_AWAY` | Ánh mắt rời màn hình (đo mống mắt) |
| `TALKING_DETECTED` | Mấp máy môi kèm giọng nói |
| `LIP_MOVEMENT` | Mấp máy môi không có tiếng |
| `PHONE_DETECTED` | Phát hiện điện thoại |
| `BOOK_DETECTED` | Phát hiện sách/tài liệu |
| `IDENTITY_MISMATCH` | Khuôn mặt không khớp hồ sơ |
| `SPOOF_DETECTED` | Nghi dùng ảnh/video giả mặt |

Danh sách nơi cần sửa (đã grep):
- `be/.../material/entity/QuizAttemptViolation.java` (docblock liệt kê type).
- `be/.../material/service/QuizService.java` → `VIOLATION_LABEL_VI` (cũng thêm `SCREENSHOT` đang thiếu).
- `fe/lib/api/quizzes.ts` → `ViolationType`.
- `fe/app/(student)/exam/[quizId]/page.tsx` → `violationLabel` switch.
- `fe/app/instructor/proctoring/attempts/[attemptId]/page.tsx` → `VIOLATION_TYPES`.
- `fe/messages/{vi,en,ja,zh}.json`.
- `ailms-mobile/src/types/quiz.ts` (chỉ thêm type để không lỗi hiển thị khi giảng viên xem trên app).
- Cột `type` dài 30 ký tự: các tên trên đều ≤ 17 ký tự, không cần migration.

Đồng thời: thêm **whitelist type ở BE** (`Set<String> ALLOWED_VIOLATION_TYPES`) trong `recordViolation`, type lạ → 400. Hiện BE nhận mọi chuỗi.

Cập nhật prompt `/assess-risk` không cần sửa code ai-worker vì BE đã chuyển nhãn tiếng Việt qua `VIOLATION_LABEL_VI`; chỉ cần kiểm tra lại kết quả chấm với dữ liệu mẫu có loại mới.

---

## 6. Bảo mật, quyền riêng tư, giới hạn

1. **Không gửi và không lưu ảnh khuôn mặt** cho chức năng danh tính; chỉ vector số. Ảnh/khung hình gửi Gemini giữ như hiện tại (đã có).
2. Embedding không bao giờ trả về FE qua API.
3. Có nút xoá dữ liệu khuôn mặt; xoá user thì cascade.
4. Màn đồng ý ghi rõ mục đích, phạm vi, thời hạn lưu (đến khi người dùng xoá hoặc xoá tài khoản).
5. **Giới hạn đã biết**: embedding tính ở client nên người am hiểu có thể giả mạo request. Giảm thiểu: validate kích thước/chuẩn ở BE, rate limit, Gemini kiểm tra khung hình ngẫu nhiên phía server, và **video bằng chứng là căn cứ cuối cùng**. Ghi rõ điều này trong báo cáo (phần hạn chế / hướng phát triển: chuyển so khớp lên server khi có hạ tầng GPU).
6. Mọi kết quả AI chỉ là **cảnh báo hỗ trợ giảng viên**, không tự kết luận gian lận (giữ đúng triết lý hiện tại).

---

## 7. Hiệu năng (mục tiêu kiểm chứng)

- Tải model lần đầu: ghi lại tổng dung lượng thật và thời gian tải (Chrome DevTools, mạng "Fast 4G").
- Trong lúc thi trên laptop tầm trung: CPU tab < 40%, không giật khi chọn đáp án. Đo bằng Performance panel 60 giây, ghi kết quả vào PR.
- Server: không thay đổi RAM (không có service mới). Xác nhận bằng `docker stats` sau khi deploy BE.
- **Thử trên một máy yếu thật** (laptop cũ, không GPU rời, RAM ≤ 8 GB): xác nhận cơ chế tự hạ nhịp hoạt động, thao tác
  chọn đáp án không giật. Ghi cấu hình máy và kết quả vào PR.

### 7.1 Vì sao server chịu được nhiều người thi cùng lúc
Phân tích hình ảnh chạy trên máy từng học viên, server chỉ nhận request nhỏ: ghi vi phạm (khi có), `face-check`
1 lần/60 giây (body ~1–4 KB, so khớp < 1 ms), khung hình gửi Gemini (đã giãn 60–120 giây). Ước lượng thô 100 người thi
đồng thời ≈ 2–5 request/giây vào BE. File model (~10–20 MB, đo lại khi làm) tải từ CDN Vercel, cache sau lần đầu,
không đi qua VPS.

### 7.2 Điểm nghẽn cần xử lý: lời gọi Gemini đồng bộ
`QuizService.analyzeProctorFrame` gọi ai-worker `/analyze-frame` bằng `RestTemplate` **đồng bộ** (Gemini mất ~1–3 giây),
giữ luồng Tomcat suốt thời gian chờ; Gemini còn có giới hạn request/phút theo gói. Làm trong Phase 4:
1. Đặt timeout rõ ràng cho RestTemplate dùng ở đây (connect 2s, read 8s) nếu chưa có.
2. Thêm giới hạn đồng thời toàn cục cho lời gọi analyze-frame (vd `Semaphore` cấu hình được, mặc định 8). Hết chỗ →
   bỏ qua lượt quét này (fail-open như hiện tại, trả `flagged=false`), ghi log `WARN` có đếm.
3. FE: phản hồi 429/503 từ endpoint này thì lùi thời gian gửi lần sau (backoff ×2, tối đa 5 phút).
4. Viết test cho nhánh "hết chỗ" và "timeout".
(Không chuyển sang Celery/async trong đợt này để giữ phạm vi nhỏ; ghi là hướng phát triển.)

### 7.3 Kiểm thử tải
Workspace có sẵn kịch bản k6 (thư mục `be-k6` trong worktrees của chủ dự án; nếu không có, viết mới trong
`be/docs/perf/k6/proctoring.js`). Kịch bản: 100 người dùng ảo, mỗi người trong 10 phút gọi `face-check` mỗi 60s,
ghi 1 vi phạm mỗi 30s, gửi `proctor-frame` mỗi 90s (dùng ảnh JPEG nhỏ cố định). **Chạy trên môi trường local/staging,
KHÔNG chạy vào server production.** Ghi p95 latency, tỉ lệ lỗi, RAM container backend vào PR.

---

## 8. Kế hoạch triển khai theo phase (TDD, mỗi phase một commit/PR nhỏ)

**Phase 1 — Nền tảng FE**
1. Cài gói, script copy wasm/model, header cache.
2. `loadVision.ts` (singleton, GPU→CPU fallback), `config.ts`.
3. Test: mock `@mediapipe/tasks-vision`, kiểm tra fallback CPU khi GPU throw.

**Phase 2 — Hàm thuần + test (chưa nối UI)**
1. `headPose.ts`, `gaze.ts`, `mouth.ts`, `objects.ts`, `fusion.ts`, `calibration.ts`.
2. Viết test **trước** cho mỗi hàm với dữ liệu landmark/blendshape giả lập (nhìn thẳng, quay trái/phải, nhìn xuống, ngáp 1 lần, nói liên tục, điện thoại score 0.4/0.7 ...).
3. `npm test` xanh.

**Phase 3 — Thay face-api bằng MediaPipe trong trang thi**
1. `useProctoringVision.ts`, thay khối `detectInterval` trong `page.tsx` (khoảng dòng 770–860) và khối load model (khoảng dòng 220–240).
2. Giữ nguyên hành vi `NO_FACE`/`MULTIPLE_FACES`/`HEAD_TURNED` + leo thang Gemini (hồi quy).
3. Thêm `EYE_GAZE_AWAY`, `TALKING_DETECTED`, `LIP_MOVEMENT`, `PHONE_DETECTED`, `BOOK_DETECTED`.
4. Kiểm tra thủ công trên trình duyệt thật với webcam: từng tình huống trong bảng mục 4.5 và 4.6.

**Phase 4 — BE nhãn + whitelist + chống nghẽn Gemini**
1. Whitelist type + nhãn mới + test JUnit (type lạ → 400, type mới → lưu được).
2. Timeout + giới hạn đồng thời cho analyze-frame (mục 7.2), FE backoff.

**Phase 5 — Danh tính**
1. Migration V179, entity, repo, service, controller, cấu hình, rate limit.
2. JUnit: cosine đúng, ownership sai → 403, attempt không IN_PROGRESS → không ghi, dimension sai → 400, không consent → 400, model đổi → `MODEL_CHANGED`.
3. FE: `loadHuman.ts`, `useFaceIdentity.ts`, UI đăng ký + đồng ý, nút xoá ở hồ sơ.
4. Hiệu chỉnh ngưỡng, ghi bảng kết quả.
5. Gỡ `@vladmandic/face-api` và model cũ.

**Phase 6 — Giảng viên + i18n + dọn dẹp**
1. Trang chi tiết attempt hiển thị loại mới (màu/biểu tượng theo mức rủi ro).
2. Đủ 4 file i18n.
3. `npm run build` (fe) và `mvn -q test` (be) xanh. Chạy `lms-verify` trước khi báo xong.

**Không làm trong đợt này:** sửa ai-worker, thêm container, sửa app mobile ngoài việc bổ sung type.

---

## 9. Giai đoạn 2 — App Android (APK)

Code web **không chạy được** trong React Native (MediaPipe Tasks Web và Human cần WebAssembly/WebGL của trình duyệt). App `ailms-mobile` (Expo SDK 58, `expo-camera`) hiện đã có: video bằng chứng, phát hiện rời app, chụp ảnh định kỳ gửi `/proctor-frame` (Gemini) — các phần này vẫn chạy trên APK.

Hướng nâng cấp khi làm mobile (cần chốt lại lúc đó):
- Chuyển sang **development build** (`expo prebuild` / EAS Build), không chạy Expo Go nữa.
- `react-native-vision-camera` + frame processor dùng **ML Kit Face Detection** (Google, có góc quay đầu Euler, xác suất mở mắt, contour môi) hoặc MediaPipe Face Landmarker bản Android qua native module → đạt `HEAD_TURNED`, `NO_FACE`, `MULTIPLE_FACES`, khẩu hình miệng.
- Điện thoại/sách: ML Kit Object Detection chỉ có nhóm thô; nên dùng TFLite EfficientDet-Lite0 qua `react-native-fast-tflite`.
- Danh tính: cần model embedding chạy native (vd MobileFaceNet TFLite) **cùng không gian vector với web** thì mới so khớp chung một hồ sơ. Nếu khác model, lưu hồ sơ riêng theo `model_name` (bảng đã có cột này).
- Endpoint BE ở mục 5.2 dùng lại nguyên vẹn.

---

## 10. Repo đã khảo sát (đọc để học, không chép nguyên khối)

Số sao đo ngày 29/11/2026 qua GitHub API.

| Repo | ⭐ | Giấy phép | Học được gì |
|---|---|---|---|
| [google-ai-edge/mediapipe](https://github.com/google-ai-edge/mediapipe) | 37.9k | Apache-2.0 | Thư viện chính. `tasks/web/vision/face_landmarker`: tuỳ chọn `outputFaceBlendshapes`, `outputFacialTransformationMatrixes`, hằng `FACE_LANDMARKS_LEFT_IRIS/RIGHT_IRIS`. |
| [vladmandic/human](https://github.com/vladmandic/human) | 3.4k | MIT | Embedding khuôn mặt, antispoof, liveness, hàm similarity. Cùng tác giả face-api. |
| [ultralytics/ultralytics](https://github.com/ultralytics/ultralytics) | 63.8k | AGPL-3.0 | Không dùng đợt này (server không đủ RAM). Tham khảo: COCO lớp 67 `cell phone`, 73 `book`. |
| [serengil/deepface](https://github.com/serengil/deepface) | 23.7k | MIT | Không dùng đợt này. Tham khảo cách verify: `DeepFace.verify(..., anti_spoofing=True)`, ngưỡng cosine theo model trong `config/threshold.py` (vd ArcFace 0.68, Facenet512 0.30 khoảng cách). |
| [vardanagarwal/Proctoring-AI](https://github.com/vardanagarwal/Proctoring-AI) | 635 | MIT | `mouth_opening_detector.py`: ghi khoảng cách môi baseline (trung bình 100 khung) rồi so ngưỡng — ý tưởng baseline cá nhân. `person_and_phone.py`: COCO lớp 0 người, 67 điện thoại. Dùng dlib/TF cũ. |
| [aungkhantmyat/The-Online-Exam-Proctor](https://github.com/aungkhantmyat/The-Online-Exam-Proctor) | 32 | không ghi | MediaPipe FaceMesh head pose (solvePnP với điểm 1, 33, 61, 199, 263, 291), YOLOv8 phát hiện `cell phone`/`book`/`laptop`, `face_recognition` so khớp ảnh hồ sơ. **Không có giấy phép → chỉ đọc ý tưởng, không sao chép mã.** |
| [Kevalshah91/Advanced-Proctoring-System](https://github.com/Kevalshah91/Advanced-Proctoring-System) | 0 | không ghi | Không dùng. |

Tài liệu chính thức:
- MediaPipe Face Landmarker: https://developers.google.com/edge/mediapipe/solutions/vision/face_landmarker
- MediaPipe Face Landmarker for Web: https://developers.google.com/edge/mediapipe/solutions/vision/face_landmarker/web_js
- MediaPipe Object Detector (Web): https://developers.google.com/edge/mediapipe/solutions/vision/object_detector/web_js
- Bài báo tham khảo cho báo cáo: AutoOEP – A Multi-modal Framework for Online Exam Proctoring, https://arxiv.org/abs/2509.10887

---

## 11. Định nghĩa "xong"

- [ ] Phase 1–6 hoàn tất, mỗi phase có commit riêng trên `feat/proctoring-v2` (fe và be).
- [ ] `npm test`, `npm run build` (fe) và test BE đều xanh; dán output vào PR.
- [ ] Kiểm thử thủ công với webcam thật cho từng loại vi phạm mới, có ảnh chụp màn hình trang giảng viên.
- [ ] Bảng hiệu chỉnh ngưỡng (gaze, head pose, miệng, similarity) đính kèm PR.
- [ ] Số đo hiệu năng mục 7 (máy tầm trung + máy yếu) và kết quả k6 mục 7.3 đính kèm PR.
- [ ] Không còn import `@vladmandic/face-api`.
- [ ] Không thêm phụ thuộc nào vào ai-worker hoặc server.
