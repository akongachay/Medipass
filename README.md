# MediPass · Backend demo

Backend Spring Boot REST API nối với giao diện `static/index.html`.

## Chạy cục bộ

Yêu cầu JDK 17 trở lên. Từ thư mục gốc dự án, nếu đã có Maven:

```powershell
cd C:\MediPass-source
mvn spring-boot:run
```

Hoặc chạy gói có sẵn sau khi build:

```powershell
java -jar target/medipass-backend-0.1.0.jar
```

Trên Windows, chạy `.\run.ps1` từ thư mục gốc. Script tự build lại gói nếu source mới hơn JAR, nên cần Maven khi có thay đổi mã nguồn.

Mở `http://localhost:8091`. Cổng 8091 tránh xung đột với dịch vụ đang giữ các cổng mặc định; đổi bằng biến `SERVER_PORT`. Script `run.ps1` cũng tạo thư mục tạm Java trong `work/tmp` để Tomcat chạy được trong môi trường này.

Backend yêu cầu khóa mã hóa riêng qua `MEDIPASS_CRYPTO_KEY` và `MEDIPASS_AUDIT_KEY` trước khi khởi động. Tạo khóa một lần, lưu an toàn ngoài repository và nạp lại cùng giá trị mỗi lần chạy; không tạo khóa mới khi đã có dữ liệu được mã hóa.

## Tài khoản, OTP và xác minh bác sĩ

- Tài khoản được lưu bền trong database; mật khẩu được băm PBKDF2. Admin không thể đăng ký công khai mà phải được bootstrap bằng biến môi trường.
- Bệnh nhân đăng ký trên app Android, nhận OTP email 6 chữ số (hết hạn sau 10 phút), rồi xác minh để kích hoạt. OTP chỉ lưu dạng HMAC, giới hạn 5 lần nhập sai, gửi lại tối thiểu cách nhau 60 giây và tối đa 5 lần/giờ cho mỗi tài khoản.
- Bác sĩ gửi số chứng chỉ cùng giấy phép JPEG/PNG/PDF tối đa 5 MB. Tệp được mã hóa trước khi lưu vào database; tài khoản chỉ đăng nhập sau khi admin xem hồ sơ và duyệt.
- Hỗ trợ đặt lại mật khẩu bằng email OTP; admin có thể xem danh sách tài khoản, duyệt/từ chối bác sĩ, khóa/mở tài khoản và xử lý yêu cầu đóng tài khoản trong app Android. Tài khoản bị khóa sẽ mất quyền truy cập ở request tiếp theo.
- Người dùng có thể xuất dữ liệu tài khoản thành ZIP, rút lại hoặc cấp lại đồng ý, và xóa vĩnh viễn tài khoản cùng dữ liệu sức khỏe do mình sở hữu. Mỗi lần đồng ý/rút lại lưu phiên bản, hash SHA-256, nội dung, phạm vi và thời điểm; bản đồng ý hiện hành là `2026-12-11-v1`. Rút đồng ý thu hồi các phiên chia sẻ và khóa các API sức khỏe cho đến khi đồng ý lại; xuất dữ liệu và xóa tài khoản vẫn dùng được.
- Audit giữ sự kiện sau khi tài khoản bị xóa bằng tham chiếu giả danh (hiển thị là “deleted account”), thay vì xóa sự kiện đó. Dữ liệu audit cũ được chuyển sang tham chiếu giả danh và ký lại chuỗi một lần khi được đọc/ghi sau nâng cấp; đây là bước chuyển đổi lịch sử, không phải sổ bất biến đã được chứng thực độc lập.

SMTP không có chế độ gửi OTP giả hoặc trả mã trong API. Cần cấu hình relay SMTP trước khi đăng ký/khôi phục mật khẩu:

```powershell
$env:SMTP_HOST = "smtp.example.com"
$env:SMTP_PORT = "587"
$env:SMTP_USERNAME = "<smtp-user>"
$env:SMTP_PASSWORD = "<smtp-password>"
$env:MEDIPASS_MAIL_FROM = "no-reply@example.com"
$env:MEDIPASS_BOOTSTRAP_ADMIN_EMAIL = "admin@example.com"
$env:MEDIPASS_BOOTSTRAP_ADMIN_PASSWORD = "<random-password-at-least-16-characters>"
.\run.ps1
```

Không ghi thông tin SMTP, mật khẩu admin hoặc khóa vào source control. Tài khoản admin bootstrap chỉ được tạo nếu chưa có; thay đổi biến môi trường không tự ghi đè mật khẩu admin đã tồn tại.

## Cơ chế đã nối

- Spring Security, mật khẩu PBKDF2, session cookie `HttpOnly` và `SameSite=Strict`, CSRF token và phân quyền theo vai trò ở backend.
- Passkey/WebAuthn qua Spring Security và WebAuthn4J. Sau khi đăng nhập, chọn **Đăng ký passkey**; trình duyệt/thiết bị yêu cầu xác minh người dùng bằng phương thức bảo vệ thiết bị sẵn có. Các thao tác chia sẻ, quét và thu hồi yêu cầu xác thực lại bằng passkey. Cần chạy trên `localhost` hoặc HTTPS. Máy chủ xác minh chữ ký WebAuthn, ứng dụng không nhận dấu vân tay hay khuôn mặt. Kho passkey dùng bộ nhớ trong Spring Security của bản demo, nên credential cần đăng ký lại sau khi backend khởi động lại.
- Hồ sơ và phạm vi chia sẻ mã hóa AES-256-GCM ở tầng ứng dụng; IV ngẫu nhiên mới cho từng bản mã.
- Hồ sơ tóm tắt (nhóm máu, dị ứng, bệnh nền, thuốc đang dùng và liên hệ khẩn cấp) được mã hóa trước khi lưu.
- Ảnh JPEG/PNG hoặc PDF tối đa 5 MB được mã hóa trên thiết bị, có thể ghi ngày khám, cơ sở và chẩn đoán, rồi đồng bộ nền bằng WorkManager khi có mạng; lỗi mạng/server được thử lại. Nhiều ảnh có thể được ghép thành một PDF. Bản ghi cục bộ được gắn với tài khoản, và worker đối chiếu phiên hiện tại trước khi upload để tránh đồng bộ nhầm khi đổi tài khoản. Sau nâng cấp, bản ghi cũ chưa có chủ sở hữu bị ẩn; bệnh nhân có thể gắn chúng với tài khoản hiện tại sau khi xác nhận. Bác sĩ chỉ lấy được nội dung ảnh qua phiên đã duyệt, còn hiệu lực và có phạm vi phù hợp.
- Đơn thuốc và kết quả xét nghiệm có payload cấu trúc, được mã hóa cùng hồ sơ sức khỏe. Ảnh tài liệu đồng bộ có thể được chủ sở hữu xem lại; bác sĩ vẫn chỉ lấy được ảnh qua phiên chia sẻ hợp lệ.
- Nhắc thuốc hỗ trợ tối đa 6 giờ/ngày, ngày lặp và khoảng ngày; nhật ký liều lưu trạng thái đã uống/hoãn/bỏ qua/quên. Lịch tái khám có cơ sở, bác sĩ, mục đích và chuẩn bị. Android đặt báo thức đúng giờ bằng AlarmManager khi người dùng cho phép nhắc chính xác, và dùng WorkManager nếu quyền đó chưa được cấp. Thông báo thuốc có thao tác Đã uống, Hoãn 15 phút và Bỏ qua; nội dung trên màn hình khóa không hiện tên thuốc hay chi tiết sức khỏe. Sau khi khởi động lại máy, lịch đã lưu được đặt lại.
- Bác sĩ có thể gửi ghi chú hoặc đơn thuốc khi bệnh nhân bật quyền đó trong phiên chia sẻ. Nội dung được mã hóa và chỉ xuất hiện trong hồ sơ sau khi bệnh nhân duyệt. Bác sĩ xem trạng thái chờ duyệt, đã duyệt hoặc từ chối. Bệnh nhân có thể tạo nhắc uống thuốc từ đơn đã duyệt.
- Trang Hôm nay gộp yêu cầu chia sẻ đang chờ, thống kê tuân thủ 7 ngày và liều trong ngày. Hồ sơ có ô tìm kiếm và nhóm theo tháng. Cảnh báo dị ứng hiện trên trang bệnh nhân và khi bác sĩ mở hồ sơ được chia sẻ.
- Bệnh nhân lưu hồ sơ người thân (đã mã hóa), xuất gói FHIR JSON gồm hồ sơ tóm tắt, thuốc, xét nghiệm và siêu dữ liệu tài liệu. Ảnh giấy tờ có thể chụp nhiều trang thành một PDF, nhập PDF/ảnh có sẵn, và đọc chữ trên ảnh bằng ML Kit để gợi ý phần ghi chú.
- QR chứa token ngẫu nhiên 256-bit, chỉ có hiệu lực 5 phút và chỉ dùng một lần. Database lưu SHA-256 của token. Bác sĩ không đọc hồ sơ trước khi bệnh nhân duyệt; thu hồi/hết hạn được kiểm tra lại ở mỗi request đọc.
- Bác sĩ khai báo cơ sở khám khi đăng ký; yêu cầu chia sẻ hiển thị tên và cơ sở khám. Hồ sơ khám lưu ngày, cơ sở khám và chẩn đoán; app hỗ trợ lọc hồ sơ theo loại và thời gian.
- Bệnh nhân xem nhật ký truy cập có thiết bị; app ký method/path/thời điểm/device ID bằng khóa EC trong Android Keystore và backend xác minh chữ ký. Nhật ký nối chuỗi HMAC-SHA256. Quản trị có thể kiểm tra `/api/admin/audit`; vai trò quản trị không có API đọc nội dung hồ sơ.
- Admin xem và xác nhận cảnh báo đăng nhập thất bại, QR không hợp lệ/quét lại, thiết bị mới và chữ ký thiết bị không hợp lệ tại `/api/admin/security-alerts`. Client cũng báo tín hiệu root/emulator, nhưng đây chỉ là heuristic do client cung cấp, không phải hardware attestation và không tự động chặn thiết bị.
- Khi có cấu hình Firebase, backend gửi FCM cho yêu cầu chia sẻ và cảnh báo quản trị; nội dung push chung, không chứa thông tin sức khỏe. App vẫn polling làm phương án dự phòng. Nếu không cấu hình Firebase, push bị tắt và app đóng có thể không nhận cập nhật kịp thời.
- `GET /api/account/export` stream ZIP gồm manifest JSON, hồ sơ, hồ sơ tóm tắt, lời nhắc, ghi chú bác sĩ, nhật ký truy cập, lịch sử đồng ý và tệp tài liệu; manifest cùng danh sách bản ghi vẫn cần bộ nhớ tỷ lệ theo dữ liệu. `POST /api/account/consent/withdraw|accept` rút/cấp lại đồng ý; `DELETE /api/account` xóa tài khoản và dữ liệu sức khỏe liên quan.
- H2 lưu dữ liệu demo tại `data/medipass*`.
- Database mặc định H2 phù hợp chạy local. Backend cũng có PostgreSQL driver; cấu hình `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` và dùng schema migration được kiểm soát trước production.

## Ứng dụng Android

Mã nguồn Android độc lập nằm trong `android-app/`. Mở thư mục này bằng Android Studio hoặc build APK debug trên Windows:

```powershell
Set-Location android-app
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :app:assembleDebug
```

Debug mặc định kết nối backend trên Android Emulator tại `http://10.0.2.2:8091/`; chạy backend trước, tạo tài khoản bệnh nhân/bác sĩ trong app và xác minh email. Tài khoản quản trị đầu tiên được cấu hình qua biến môi trường backend. Ứng dụng hỗ trợ bệnh nhân, bác sĩ và quản trị; CameraX chụp tài liệu, lưu mã hóa bằng SQLCipher/Android Keystore rồi đồng bộ ảnh lên server; hỗ trợ hồ sơ tóm tắt, lời nhắc thuốc/tái khám và duyệt nội dung bác sĩ gửi. CameraX + ML Kit quét QR, xác thực sinh trắc học cho chia sẻ/duyệt/thu hồi, `FLAG_SECURE` và R8 cho release.

### Bật FCM push

Push là tùy chọn; cần cấu hình cùng một Firebase project cho ứng dụng Android và backend:

1. Tạo Firebase Android app với application ID của MediPass, tải `google-services.json` vào `android-app/app/`.
2. Tạo service-account credential có quyền gửi Firebase Cloud Messaging, lưu file ngoài repository với quyền truy cập hạn chế.
3. Cấu hình backend trước khi chạy:

```powershell
$env:MEDIPASS_FCM_PROJECT_ID = "<firebase-project-id>"
$env:MEDIPASS_FCM_SERVICE_ACCOUNT = "C:\secure\medipass-fcm-service-account.json"
```

Không commit `google-services.json` hoặc service-account key. Khi thiếu cấu hình, backend ghi cảnh báo và chỉ còn polling; push thực tế cần được xác nhận bằng Firebase project triển khai của chủ hệ thống.

Release bắt buộc cấu hình API HTTPS thật:

```powershell
Set-Location android-app
.\gradlew.bat :app:assembleRelease -PmedipassApiBaseUrl=https://your-api-host/
```

Backend đã có onboarding email OTP, quản lý trạng thái tài khoản, hồ sơ xác minh bác sĩ và API quản trị. Đây vẫn chưa phải bản production-ready: cần SMTP thật, database production/migration, khóa riêng được quản lý an toàn, HTTPS/cookie secure, sao lưu/khôi phục, giám sát, rà soát pháp lý nội dung chính sách đồng ý, chính sách lưu giữ dữ liệu và kiểm thử bảo mật/vận hành. Không dùng dữ liệu demo cho mục đích sản xuất.

## Cấu hình khóa

`application.yml` không cung cấp khóa mặc định. Backend từ chối khởi động nếu `MEDIPASS_CRYPTO_KEY` không giải mã thành đúng 32 byte hoặc `MEDIPASS_AUDIT_KEY` ngắn hơn 32 ký tự. Có thể tạo khóa ngẫu nhiên bằng PowerShell:

```powershell
$cryptoBytes = New-Object byte[] 32
$auditBytes = New-Object byte[] 48
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($cryptoBytes)
$rng.GetBytes($auditBytes)
$env:MEDIPASS_CRYPTO_KEY = [Convert]::ToBase64String($cryptoBytes)
$env:MEDIPASS_AUDIT_KEY = [Convert]::ToBase64String($auditBytes)
$rng.Dispose()
```

Chạy lệnh tạo khóa một lần rồi lưu chúng an toàn ngoài repository; nạp lại đúng các giá trị đã lưu ở những lần chạy tiếp theo. Đổi khóa AES sẽ khiến bản ghi cũ không giải mã được; việc xoay khóa cần quy trình re-encryption. Bản demo chưa có lưu trữ khóa chuyên dụng, certificate pinning phía Android, Play Integrity/hardware attestation hay quy trình backup/khôi phục khóa.

## API chính

- `GET /api/health`, `GET /api/auth/csrf`, `POST /api/auth/login`, `GET /api/auth/me`, `POST /api/auth/logout`
- `GET|POST /api/records`, `PUT|DELETE /api/records/{id}` (bệnh nhân; cập nhật dùng version để tránh ghi đè)
- `POST /api/prescriptions`, `POST /api/lab-results` (bệnh nhân; dữ liệu cấu trúc được mã hóa trong hồ sơ)
- `GET|PUT /api/profile`, `GET|POST|DELETE /api/documents`, `GET /api/documents/{id}/content` (bệnh nhân; JPEG, PNG hoặc PDF tối đa 5 MB)
- `GET|POST|DELETE /api/reminders`, `GET /api/dose-logs`, `GET /api/dose-logs/adherence`, `POST /api/dose-logs/{id}/taken|skip|snooze`, `GET /api/contributions` (bệnh nhân), `GET /api/contributions/doctor` (bác sĩ)
- `GET|POST /api/family`, `DELETE /api/family/{id}` (bệnh nhân), `GET /api/fhir/patient` (bệnh nhân, Bundle FHIR JSON)
- `GET|POST /api/appointments`, `PUT /api/appointments/{id}/status`, `DELETE /api/appointments/{id}` (bệnh nhân)
- `POST /api/shares`, `POST /api/shares/scan`, `GET /api/shares`, `POST /api/shares/{id}/approve|deny|revoke`
- `GET /api/shares/doctor`, `GET /api/shares/{id}/records` (bác sĩ, phiên hợp lệ)
- `GET /api/shares/{id}/profile`, `GET /api/shares/{id}/documents`, `GET /api/shares/{id}/documents/{documentId}/content` (bác sĩ, phạm vi phiên hợp lệ)
- `POST /api/shares/{id}/contributions` (bác sĩ); `POST /api/contributions/{id}/approve|reject` (bệnh nhân)
- `GET /api/admin/audit`, `GET /api/admin/audit/events` (admin)
- `GET /api/admin/security-alerts`, `POST /api/admin/security-alerts/{id}/acknowledge` (admin)
- `POST /api/devices/register|push-token|push-token/remove|signals` (thiết bị đã đăng nhập; token/signals yêu cầu chữ ký khóa thiết bị)
- `GET /api/activity` (bệnh nhân: nhật ký truy cập)
- `GET /api/account/export`, `POST /api/account/consent/withdraw|accept`, `DELETE /api/account` (bệnh nhân/bác sĩ)
- `POST /api/auth/register`, `POST /api/auth/register/verify|resend`
- `POST /api/auth/password/reset/start|complete`, `POST /api/auth/account/closure-request`
- `GET /api/admin/accounts`, `GET /api/admin/accounts/{id}/license-document`
- `POST /api/admin/accounts/{id}/doctor/approve|reject`, `/suspend`, `/reactivate`, `/close`
- WebAuthn: `/webauthn/register/options`, `/webauthn/register`, `/webauthn/authenticate/options`, `/login/webauthn`
