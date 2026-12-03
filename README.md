# Ham Học Backend

Backend cho ứng dụng học ngôn ngữ Ham Học. Phần base cung cấp API tạo tài khoản khách, lấy hồ sơ và đổi refresh token.

## Yêu cầu

- JDK 21 và `JAVA_HOME` trỏ tới thư mục JDK.
- Docker Desktop đang chạy Linux containers.
- Maven Wrapper có sẵn trong repo.

Dự án dùng Spring Boot 4.0.10, MyBatis Spring Boot Starter 4.0.0, PostgreSQL 16 và Flyway.

## Chạy local trên Windows

Mở PowerShell tại thư mục gốc của repo. Nếu chưa có `.env`, tạo từ mẫu:

```powershell
Copy-Item .env.example .env
```

Mở `.env` trong IDE và thay giá trị mẫu của `HAMHOC_JWT_SECRET` bằng khóa ngẫu nhiên riêng cho máy dev. Có thể sinh khóa bằng PowerShell:

```powershell
$jwtBytes = New-Object byte[] 32
$jwtRandom = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$jwtRandom.GetBytes($jwtBytes)
$jwtRandom.Dispose()
[Convert]::ToBase64String($jwtBytes) | Set-Clipboard
```

Dán giá trị từ clipboard vào sau `HAMHOC_JWT_SECRET=` trong `.env`. Giữ `.env` trên máy và dùng `.env.example` để chia sẻ mẫu cấu hình. Nếu thiếu secret hoặc secret ngắn hơn 32 byte UTF-8, ứng dụng sẽ từ chối khởi động.

Chạy PostgreSQL và Spring Boot:

```powershell
docker compose up -d --wait
$env:JAVA_TOOL_OPTIONS = '-Duser.timezone=UTC'
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

Profile `local` đọc `.env`. Nếu terminal đã đặt các biến môi trường cùng tên, giá trị trong terminal được ưu tiên. Dùng một terminal mới nếu muốn thử đúng cấu hình vừa lưu trong `.env`.

Cấu hình múi giờ JVM về UTC giúp tránh lỗi kết nối nếu Java trên Windows gửi tên múi giờ `Asia/Saigon` mà PostgreSQL không chấp nhận. Múi giờ mặc định của tài khoản vẫn là `Asia/Ho_Chi_Minh`.

Kiểm tra app đã chạy:

```powershell
curl.exe -i http://localhost:8080/actuator/health
```

## Thử ba API

Chạy các lệnh trong một cửa sổ PowerShell thứ hai. Các token được giữ trong biến để dùng cho request tiếp theo.

```powershell
$baseUrl = 'http://localhost:8080'

# 1. Tạo tài khoản khách. Mong đợi HTTP 201.
$guest = curl.exe -fsS `
    -H "Content-Type: application/json" `
    -H "X-Platform: android" `
    -H "X-App-Version: 1.0.0" `
    --data-binary "{}" `
    "$baseUrl/v1/auth/guest" | ConvertFrom-Json

# 2. Đọc hồ sơ. Mong đợi HTTP 200.
curl.exe -i `
    -H "Authorization: Bearer $($guest.access_token)" `
    "$baseUrl/v1/me"

# 3. Đổi refresh token. Mong đợi HTTP 200 và token mới.
$refreshBody = @{ refresh_token = $guest.refresh_token } | ConvertTo-Json -Compress
$rotated = $refreshBody | curl.exe -fsS `
    -H "Content-Type: application/json" `
    --data-binary '@-' `
    "$baseUrl/v1/auth/refresh" | ConvertFrom-Json

[pscustomobject]@{
    ExpiresIn = $rotated.expires_in
    RefreshTokenChanged = (
        -not [string]::IsNullOrEmpty($rotated.refresh_token) -and
        $rotated.refresh_token -cne $guest.refresh_token
    )
}
```

Refresh token cấp mới có hạn 180 ngày cho khách (`hamhoc.jwt.guest-refresh-ttl`) và 60 ngày cho thành viên (`hamhoc.jwt.refresh-ttl`). Khi khách nâng cấp, token hiện tại giữ nguyên ngày hết hạn và lần xoay tiếp theo cấp token thành viên. Sau khi refresh thành công, client phải lưu refresh token mới. Gửi lại token cũ đã bị thu hồi và vẫn còn hạn sẽ nhận `401 refresh_invalid`, đồng thời các refresh token còn hiệu lực của thiết bị sẽ bị thu hồi.

## Cấu trúc dự án

- `src/main/java/vn/hamhoc/common/` chứa cấu hình, bảo mật, filter HTTP và định dạng lỗi dùng chung.
- `src/main/java/vn/hamhoc/auth/` xử lý tạo guest và đổi refresh token.
- `src/main/java/vn/hamhoc/user/` đọc hồ sơ và tính số tim hiện tại.
- `src/main/resources/sql/` chứa mapper XML của MyBatis theo từng module.
- `src/main/resources/db/migration/` chứa migration Flyway.
- `src/test/java/` chứa unit test, test hợp đồng HTTP và test tích hợp PostgreSQL.

Controller gọi service, service xử lý nghiệp vụ và gọi repository, repository dùng MyBatis để truy cập DB. Module này cần nghiệp vụ của module khác thì gọi qua service. `common` không phụ thuộc vào module nghiệp vụ.

## Hợp đồng HTTP

API thành công trả dữ liệu trực tiếp dưới dạng JSON `snake_case`. Lỗi có cùng cấu trúc:

```json
{
  "error": {
    "code": "refresh_invalid",
    "message": "Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại"
  }
}
```

Flutter dùng `code` để xử lý theo loại lỗi và có thể hiển thị trực tiếp `message`. Backend trả `X-Request-Id` để tra cứu log của request.

| HTTP | `error.code`                      |
| ---- | --------------------------------- |
| 400  | `bad_request`                     |
| 401  | `unauthorized`, `refresh_invalid` |
| 403  | `forbidden`                       |
| 404  | `not_found`                       |
| 409  | `conflict`                        |
| 422  | `validation_failed`               |
| 426  | `upgrade_required`                |
| 429  | `too_many_requests` (mã dự phòng) |
| 500  | `internal_error`                  |

## Chạy test

```powershell
$env:JAVA_TOOL_OPTIONS = '-Duser.timezone=UTC'
.\mvnw.cmd verify
```

Để chạy đủ test, bật Docker Desktop. Testcontainers tự khởi động PostgreSQL riêng cho test tích hợp. Nếu Docker không khả dụng, test tích hợp được ghi nhận là `Skipped`.

### API email (BE-2)

| API | Yêu cầu | Thành công |
|---|---|---|
| `POST /v1/auth/upgrade/email` | Bearer của khách và JSON `email`, `password` | 202, `expires_in: 600`, `resend_after: 60` |
| `POST /v1/auth/upgrade/email/verify` | Bearer của khách và JSON `code` dạng chuỗi | 200, `id` giữ nguyên và `is_guest: false` |
| `POST /v1/auth/upgrade/email/resend` | Bearer của khách có email đang chờ xác nhận | 202, `expires_in: 600`, `resend_after: 60` |
| `POST /v1/auth/login` | JSON `email`, `password` và header `X-Platform: android\|ios` | 200, `access_token`, `refresh_token`, `expires_in` |
| `POST /v1/auth/upgrade/google` | Bearer của khách và JSON `id_token` | 200, `id` giữ nguyên và `is_guest: false` |
| `POST /v1/auth/login/google` | JSON `id_token` và header thiết bị `X-Platform` như đăng nhập email | 200, `access_token`, `refresh_token`, `expires_in` |
| `POST /v1/auth/forgot-password` | JSON `email` | 202 với cả email đã xác nhận, chưa xác nhận hoặc chưa tồn tại |
| `POST /v1/auth/reset-password` | JSON `email`, `code` dạng chuỗi và `password` mới | 204 |
| `POST /v1/auth/logout` | Bearer và JSON `refresh_token` của thiết bị, hoặc `all_devices: true` | 204 |
| `DELETE /v1/me` | Bearer | 204, đánh dấu xóa và thu hồi toàn bộ phiên làm mới |

Nâng cấp gồm hai bước: gửi email và mật khẩu, sau đó nhập mã xác nhận. Tài khoản vẫn là khách và chưa lưu địa chỉ email vào `users` cho tới khi mã hợp lệ. Email đã thuộc tài khoản khác trả `409 identity_in_use` khi gửi hoặc nếu có tài khoản khác xác nhận trước.

Mật khẩu mới dài ít nhất 8 ký tự và tối đa 72 byte UTF-8. Mã có 6 chữ số (giữ số 0 đầu), hết hạn sau 10 phút và bị vô hiệu sau 5 lần nhập sai. Mã sai hoặc hết hạn trả 422 với `code_invalid` hoặc `code_expired`. Mỗi email và mỗi tài khoản có tối đa 5 lượt gửi trong một giờ, cách nhau ít nhất 60 giây, tính chung mã xác nhận và mã đặt lại mật khẩu. Yêu cầu quên mật khẩu bị giới hạn vẫn trả 202 và không gửi email. Đặt lại mật khẩu thu hồi các refresh token cũ.

| Trạng thái | Hành vi |
|---|---|
| `pending` | Dự phòng trong schema. Luồng hiện tại chưa tạo tài khoản ở trạng thái này. |
| `active` | Trạng thái lúc tạo khách. Có thể dùng app và nâng cấp email. |
| `locked` | Service nội bộ đặt lý do khóa và thu hồi refresh token. Đăng nhập với mật khẩu đúng trả 403 `account_locked` khi khóa còn hiệu lực. Đăng nhập hoặc refresh có thể tự mở khóa khi hết hạn, và refresh token đã thu hồi vẫn bị từ chối. |
| `deleted` | Chặn đăng nhập, thu hồi refresh token, giải phóng email và xóa mã cùng các phương thức đăng nhập. |

Tác vụ chạy mỗi giờ. Tài khoản đã xóa được giữ **30 ngày** mặc định qua `hamhoc.account.purge-after=P30D` (biến môi trường `HAMHOC_ACCOUNT_PURGE_AFTER`), sau đó xóa hẳn theo quan hệ cascade. Các mã đã dùng hoặc hết hạn quá một ngày cũng được dọn.

Sau 10 lần đăng nhập sai trong 15 phút theo email hoặc IP, phạm vi tương ứng bị khóa thêm 15 phút và API trả 429. Bộ đếm dùng Caffeine, áp dụng cho triển khai một instance. IP lấy từ `getRemoteAddr()`; cấu hình bỏ qua `X-Forwarded-For`. Sau reverse proxy, giới hạn IP tính theo địa chỉ kết nối của proxy.

SMTP lấy cấu hình Spring Mail qua `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`, `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD` và tùy chọn xác thực/TLS. Đặt `HAMHOC_MAIL_FROM` theo môi trường. Profile `local` ghi mã vào log khi chưa cấu hình SMTP và không ghi địa chỉ người nhận. Các profile triển khai không ghi mã hoặc email.

`./mvnw verify` dùng Testcontainers với PostgreSQL 16 theo mặc định. Có thể chọn image PostgreSQL tương thích qua `HAMHOC_TEST_POSTGRES_IMAGE`. Khi Docker không khả dụng, có thể chạy cùng bộ kiểm thử với một **database PostgreSQL 16 riêng cho test** bằng `HAMHOC_TEST_JDBC_URL`, `HAMHOC_TEST_DB_USER` và `HAMHOC_TEST_DB_PASSWORD`.


### Đăng nhập Google

Đặt `HAMHOC_GOOGLE_CLIENT_IDS` thành danh sách Client ID phân tách bằng dấu phẩy. Mặc định BE chấp nhận audience Web và Android đã cấp. Khi có Client ID iOS, thêm ID vào danh sách cấu hình mà không cần sửa code BE. Luồng Google trên iOS và Apple Sign-In được triển khai ở phase sau. BE xác thực ID token với JWKS Google và không cần client secret. Audience hợp lệ và nền tảng phiên là hai cấu hình độc lập. Schema hiện chỉ cấp phiên thiết bị Android/iOS và chưa nhận `X-Platform: web`.

Đăng nhập Google ưu tiên identity theo `sub`. Nếu chưa liên kết, BE tìm tài khoản có email đã xác nhận để thêm identity. Khi không tìm thấy tài khoản, BE trả 404. Tài khoản đã xóa mà vẫn còn identity trả 401. Luồng xóa hiện hành xóa identity nên đăng nhập sau khi xóa hoàn tất trả 404 nếu không còn tài khoản phù hợp.

Mã Google không hợp lệ được tính vào giới hạn theo IP kết nối trực tiếp. Sự kiện `upgrade_guest` ghi sau commit vào log ứng dụng vì schema hiện chưa có bảng `audit_logs`.

## BE-3 · Nhập và phát hành nội dung

Mọi API dưới đây cần Bearer access token của tài khoản đang hoạt động. Editor và admin được nhập và liệt kê. Chỉ admin được phát hành hoặc thu hồi. Thiếu phiên hợp lệ nhận 401, thiếu quyền nhận 403. Để cấp quyền admin đầu tiên, tạo tài khoản Ham Học rồi cập nhật đúng UUID bằng kết nối quản trị PostgreSQL.

```sql
UPDATE users SET role = 'admin' WHERE id = '<UUID đã xác minh>' AND status = 'active';
```

| API | Dữ liệu | Kết quả |
| --- | --- | --- |
| `POST /v1/admin/content/import` | Multipart gồm `lexicon.json`, các `unit.json` và các `lesson_*.json` của một khóa | 200 với số bài, nghĩa và ký hiệu mới/sửa, cùng `draft_id` và `draft_version` |
| `GET /v1/admin/content/releases` | Bearer | 200 với danh sách bản phát hành và `lesson_count` |
| `POST /v1/admin/content/releases/{id}/publish` | Bearer | 200 sau khi bản nháp có bài chuyển sang `published`. Bản không còn nháp hoặc nháp rỗng trả 409 |
| `POST /v1/admin/content/releases/{id}/rollback` | Bearer | 200 sau khi bản đang phát hành mới nhất chuyển sang `rolled_back` và khôi phục phiên bản trước |

Gửi mỗi tệp với tên part là tên tệp gốc. Có thể lặp lại tên part, chẳng hạn `unit.json` cho nhiều unit. Backend nhóm theo mã trong JSON. Ví dụ từ thư mục gói B5a v4 đã giải nén:

```bash
args=()
while IFS= read -r -d '' path; do
  args+=(-F "${path##*/}=@$path;type=application/json")
done < <(find content/vi-ko -type f -name '*.json' -print0)
curl --fail-with-body -H "Authorization: Bearer $ADMIN_TOKEN" "${args[@]}" \
  "$BASE_URL/v1/admin/content/import"
```

Import kiểm schema v4, kiểm chéo mục lục, tham chiếu và đáp án, rồi ghi dữ liệu trong một transaction. Tệp lỗi trả 422 với `error.code = validation_failed` và `error.details` chỉ rõ tệp, bài tập hoặc đường dẫn lỗi. Import lại bài giống hệt giữ ID và version. Bài mới được đưa vào bản nháp ở version 1. Nội dung sửa được ghi thành phiên bản mới và đưa vào bản nháp. Bản người học đang thấy vẫn do `published_version` xác định. Từ điển (`senses`, `symbols`, `examples`) cập nhật ngay khi nhập, không qua bản nháp. Các mục chưa có tệp (`planned`) được giữ trong manifest của unit.

`audio.key` yêu cầu `credit` theo schema v4. Import upsert `media_assets` theo key và kiểm mọi audio key trong bài tập trước khi ghi. TTS không có key không tạo dòng media. Các tên ảnh và SVG dạng chuỗi trong gói v4 là tham chiếu asset đi kèm, không mang metadata credit. `in_house` được schema DB dành sẵn cho nội dung do nhóm sản xuất.

Phát hành cập nhật bài và bản nháp trong cùng transaction. Mỗi bản giữ snapshot và bài tập theo version. Thu hồi bản đang phát hành mới nhất khôi phục `published_version` của từng bài về lần phát hành trước đó, hoặc để trống nếu bài chưa từng phát hành trước bản đó. Các sự kiện `import_content`, `publish_release` và `rollback_release` được ghi log có cấu trúc sau commit. CMS web, API đọc bài học của BE-4 và nhập câu hỏi placement sẽ làm ở bước sau.
