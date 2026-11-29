# Hướng dẫn nạp dữ liệu demo lên server (dành cho người/AI chạy trên VPS)

> Có thể copy nguyên file này cho Claude/AI trên máy chủ và bảo nó làm theo từng bước.
> Quy tắc: **chỉ THÊM dữ liệu, không xóa, không `TRUNCATE`, không `docker compose down -v`, không `FLUSHDB` Redis.** Dừng và hỏi người dùng nếu gặp điều gì lạ.

## 1. Bối cảnh

- Backend có bộ nạp dữ liệu demo `com.lms.demo.DemoDataLoader`, dữ liệu nằm ở `be/src/main/resources/demo/courses.json`.
- Bộ dữ liệu hiện tại: **250 khóa tiếng Anh** (đều PUBLISHED), **4.498 bài học** từ playlist YouTube, 85 giảng viên, 15 danh mục. Mỗi khóa có đủ `learningOutcomes`, `requirements`, `targetAudience`.
- Bộ nạp thêm giảng viên, 80 học viên, ghi danh, thanh toán PAID giả lập, đánh giá, chứng chỉ, XP và streak. Mọi tài khoản demo có email **`@example.com`**, dùng chung một mật khẩu.
- DB chính là **MySQL 8** (container `lms_mysql`). Supabase chỉ dùng làm kho vector cho AI worker, **không** chứa dữ liệu khóa học.
- Bộ nạp **idempotent**: chạy lại không nhân đôi. Nó chỉ tạo khóa chưa có (theo `slug`), tài khoản chưa có (theo `email`), danh mục chưa có (theo `slug`).
  - Với khóa demo *đã tồn tại*, nó cập nhật tên, mô tả, ảnh bìa, 3 mục tiêu khóa học, tên chương, tên/mô tả bài; với giảng viên demo, cập nhật ảnh/tiêu đề/giới thiệu. Không đụng giá, trạng thái, ghi danh, thanh toán.
  - Nếu server từng nạp bộ demo cũ (65 khóa), các khóa cũ không có trong file mới vẫn **được giữ nguyên**, không bị xóa.

## 1b. Điều kiện bắt buộc

1. Server phải chạy code backend **có cả**: migration `V176__course_goals.sql`, bộ nạp đã hỗ trợ 3 trường mục tiêu, và file `courses.json` 250 khóa. Kiểm tra:

```bash
ls src/main/resources/db/migration/V176__course_goals.sql
grep -c learningOutcomes src/main/java/com/lms/demo/DemoCatalog.java      # phải >= 1
node -e "console.log(require('./src/main/resources/demo/courses.json').courses.length)"   # phải là 250
```

2. Nếu một trong ba lệnh không đạt, code chưa được merge/pull: **dừng và báo người dùng**. Không chép tay từng phần.

## 2. Kiểm tra trước khi chạy (bắt buộc)

Trong thư mục `be` trên server (nơi có `docker-compose.yml` và `.env`):

```bash
git status && git log --oneline -3          # đảm bảo đang ở develop đã có bộ nạp demo
ls src/main/resources/demo/courses.json     # file dữ liệu phải tồn tại
grep -E '^SPRING_PROFILES_ACTIVE' .env      # ghi nhận profile đang dùng (dev/prod)
```

**Kiểm tra trùng slug với khóa thật** (nếu có dòng trả về, DỪNG và báo người dùng — khóa đó sẽ bị ghi đè nội dung hiển thị):

```bash
SLUGS=$(node -e "const d=require('./src/main/resources/demo/courses.json');console.log(d.courses.map(c=>\"'\"+c.slug+\"'\").join(','))")
docker exec lms_mysql sh -c "mysql -uroot -p\"\$MYSQL_ROOT_PASSWORD\" \"\$MYSQL_DATABASE\" -e \"SELECT slug,title,created_at FROM courses WHERE slug IN ($SLUGS);\""
```

(Nếu máy chủ không có Node, mở `courses.json` và lấy các trường `slug` bằng cách khác. Kết quả mong đợi: không có dòng nào, hoặc chỉ là các khóa demo đã nạp trước đó.)

## 3. Sao lưu DB

```bash
mkdir -p ~/backups && docker exec lms_mysql sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction "$MYSQL_DATABASE"' > ~/backups/lms_before_demo_$(date +%Y%m%d_%H%M).sql
ls -la ~/backups | tail -2     # file phải có dung lượng > 0
```

## 4. Bật bộ nạp

Thêm vào cuối `be/.env` (file không được commit). Mật khẩu chung cho mọi tài khoản demo do người dùng báo riêng cho bạn — **hỏi người dùng nếu chưa có, không tự đặt, không ghi mật khẩu vào log/chat/commit**:

```
APP_DEMO_SEED_ENABLED=true
APP_DEMO_SEED_PASSWORD=<mật khẩu người dùng cung cấp>
```

Build lại và chạy backend (Flyway sẽ tự chạy các migration mới của `develop` trước):

```bash
docker compose up -d --build backend
```

## 5. Theo dõi tiến trình

Nạp 250 khóa ghi hàng chục nghìn bản ghi trong **một giao dịch**, mất khoảng **30 phút trên máy dev** (server có thể lâu hơn). Trong lúc đó container có thể báo `unhealthy` — đó là bình thường, **không restart** (restart sẽ rollback và phải nạp lại từ đầu). Trước khi chạy, bảo đảm máy còn trống RAM (backend giới hạn 1536 MB). Chờ tới khi thấy dòng thành công:

```bash
docker logs -f lms_backend 2>&1 | grep -E "Nap du lieu demo|APPLICATION FAILED|Caused by"
```

Kết quả mong đợi: `Nap du lieu demo: <số> khoa moi, <vài nghìn> ghi danh (...)` (250 khóa mới trên server chưa có dữ liệu demo; ít hơn nếu một số khóa đã có). Nếu `APPLICATION FAILED`, dừng lại, đọc lỗi và báo người dùng. Không sửa dữ liệu bằng tay.

## 6. Tắt cờ nạp

```bash
sed -i 's/^APP_DEMO_SEED_ENABLED=true/APP_DEMO_SEED_ENABLED=false/' .env
docker compose up -d backend
```

## 7. Xóa cache Redis (nếu bỏ bước này, trang chủ vẫn hiện danh mục/khóa cũ)

Chỉ xóa đúng 3 nhóm khóa cache, **không dùng FLUSHDB** (sẽ làm mọi người bị đăng xuất):

```bash
PW=$(grep '^REDIS_PASSWORD=' .env | cut -d= -f2-)
for p in 'categories::*' 'publicCourseSearch*' 'courseDetails::*'; do
  docker exec lms_redis redis-cli -a "$PW" --no-auth-warning --scan --pattern "$p" \
    | while IFS= read -r k; do docker exec lms_redis redis-cli -a "$PW" --no-auth-warning del "$k" >/dev/null; done
done
```

## 8. Kiểm tra kết quả

```bash
docker exec lms_mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" "$MYSQL_DATABASE" -e "
SELECT (SELECT COUNT(*) FROM courses WHERE status=\"PUBLISHED\") published,
       (SELECT COUNT(*) FROM categories) categories,
       (SELECT COUNT(*) FROM users WHERE email LIKE \"%@example.com\") demo_users,
       (SELECT COUNT(*) FROM enrollments) enrollments;"'
curl -s https://46.224.175.90.nip.io/api/v1/categories | head -c 400
```

Mong đợi: ít nhất 15 danh mục, số khóa đã xuất bản tăng thêm đúng bằng số khóa mới ở bước 5, khoảng 165 tài khoản `@example.com`. Kiểm tra mục tiêu khóa học:

```bash
docker exec lms_mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" "$MYSQL_DATABASE" -e "SELECT COUNT(*) co_muc_tieu FROM courses WHERE learning_outcomes IS NOT NULL;"'
```

Phải >= 250. Mở trang chủ, `/community`, một trang chi tiết khóa; đăng nhập thử một tài khoản demo (ví dụ giảng viên `codevolution@example.com`).

## 9. Việc tùy chọn: đánh index embedding cho Course Discovery (AI)

Các khóa mới chưa có vector trên Supabase nên Course Discovery bằng AI chưa tìm thấy theo ngữ nghĩa (lọc/tìm kiếm thường vẫn chạy). Để index hàng loạt (tốn quota Gemini, làm sau khi người dùng đồng ý):

```bash
curl -X POST https://46.224.175.90.nip.io/api/internal/courses/embeddings/backfill -H "X-Internal-Token: <INTERNAL_API_TOKEN trong .env>"
```

## 10. Lưu ý

- Doanh thu, học viên, thanh toán demo (`txn_ref` bắt đầu bằng `DEMO-`) sẽ hiện trên trang admin/giảng viên như dữ liệu của hệ thống. Người dùng đã đồng ý điều này, không cần chạy riêng trên staging.
- Mọi tài khoản demo (`@example.com`) dùng chung một mật khẩu (giá trị bạn đã đặt ở bước 4); đăng nhập thử bằng tài khoản giảng viên/học viên demo như bước 8.
- Ảnh là đường dẫn ngoài (YouTube `i.ytimg.com`, `yt3.googleusercontent.com`, `randomuser.me`, `dicebear.com`, Unsplash), không lưu trên server. Frontend cần bản `develop` mới (đã khai báo `images.unsplash.com` trong `next.config.ts`).
- Script `be/scripts/demo/cleanup-local-courses.sql` **chỉ dành cho máy local**, không chạy trên server.
- Rút lui: khôi phục từ file sao lưu ở bước 3. (Chưa có script gỡ riêng cho dữ liệu demo; có thể nhờ viết thêm nếu cần.)
