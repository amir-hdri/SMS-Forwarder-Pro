# Forward BarPro - مستندات کامل API سرور و وب‌هوک بارپرو (API Documentation)

این سند قرارداد **بک‌اند محلی این مخزن** (`backend/app/`) را بر اساس سورس فعلی (2.5.2، کامیت `ceafb22`) تشریح می‌کند. این بک‌اند FastAPI برای آزمون و پشتیبانی از مسیر دریافت/ولت/اتوماسیون است و **جایگزین سرور تولیدی `BarPro-main` نیست**؛ مسیرهای فعال‌سازی (`/api/v1/otp/bootstrap/*`، `/api/v1/otp/enroll`، `/api/v1/otp/hub-enroll`)، صدور واقعی بارنامه و سرویس‌های عملیاتی در `BarPro-main` پیاده‌سازی شده‌اند.

---

## فهرست اندپوینت‌ها

`api_v1_router` با پیشوند `/api/v1` مسیرهای روتر `rpa` را **دو بار** با پیشوندهای `/rpa` و `/otp` mount می‌کند؛ بنابراین هر مسیر زیر با هر دو پیشوند `/api/v1/otp/...` و `/api/v1/rpa/...` در دسترس است.

| متد | مسیر (با پیشوند `/api/v1/otp` یا `/api/v1/rpa`) | کاربرد | احراز هویت |
|---|---|---|---|
| `POST` | `/sms-forwarder` | وب‌هوک اصلی دریافت پیامک راننده/هاب (canonical) | `X-OTP-Webhook-Token` یا الیاس‌ها/توکن مسیر شماره‌دار |
| `POST` | `/webhook` | الیاس وب‌هوک اصلی (در OpenAPI پنهان) | همان |
| `POST` | `/sms-forwarder/{phone}` | وب‌هوک با شمارهٔ راننده در مسیر (پنهان) | توکن سراسری یا توکن محدود به همان شماره |
| `POST` | `/webhook/{phone}` | الیاس مسیر شماره‌دار (پنهان) | همان |
| `POST` | `/sms-gateway` | دریافت رلهٔ پیامک فالبک مودم GSM از هاب | همان احراز هویت (بدون replay protection) |
| `POST` | `/sms-gateway/webhook` | الیاس `/sms-gateway` | همان |
| `POST` | `/sms-gateway/{phone}` | الیاس شماره‌دار (پنهان) | همان |
| `POST` | `/sms-inbound-relay` | الیاس دیگر `/sms-gateway` | همان |
| `GET` | `/health` (در ریشه، نه زیر `/api/v1`) | بررسی سلامت با ping ردیس | بدون احراز هویت |

> در 2.5.2، اپ اندروید اول به مسیر مرکزی `http://87.107.160.251/api/v1/otp/sms-forwarder` (با پورت ۸۰) ارسال می‌کند و در نقش Driver آدرس را در صورت معتبر بودن توکن ۶۴ رقمی هگز به `/sms-forwarder/<phone>` تبدیل می‌کند. در نقش Hub، درخواست‌های دارای توکن `HUB1_...` با هدرهای امضای `X-OTP-Hub-Signature` ارسال می‌شوند؛ **این بک‌اند محلی هدر امضای هاب را بررسی نمی‌کند** و پذیرفتن `HUB1_...` در `/sms-gateway` به سرور تولیدی `BarPro-main` یا مسیر دارای شماره وابسته است (جزئیات در [OTP_RECEIVE_SEND_AUDIT_2026-12-06.fa.md](OTP_RECEIVE_SEND_AUDIT_2026-12-06.fa.md)).

---

## ۱. احراز هویت (Authentication)

- هدرهای پذیرفته‌شده: `X-OTP-Webhook-Token`، `X-Forwarder-Secret`، `X-Webhook-Token` و `X-Gateway-Secret` (نام‌ها case-insensitive خوانده می‌شوند).
- مقدار `SMS_FORWARDER_SECRET` سرور باید غیرخالی باشد؛ در `ENVIRONMENT=production` مقدارهای placeholder مثل `change-me-to-a-secure-random-token`، `secret`، `123456`، `password` و `sms-forwarder-secure-key-2026` با `401` رد می‌شوند. `Settings.validate_production()` طول حداقل ۱۶ کاراکتر را بررسی می‌کند، ولی در `create_application()` به‌طور خودکار صدا زده نمی‌شود.
- اگر چند هدر هم‌زمان فرستاده شوند، **همهٔ آن‌ها باید مقدار یکسان داشته باشند**؛ هدر خالی یا مقدار متفاوت → `401` (`Authentication failed: Conflicting authentication tokens.`).
- اگر توکن با `SMS_FORWARDER_SECRET` برابر نباشد، فقط مسیر دارای شماره (`/sms-forwarder/{phone}`، `/webhook/{phone}`، `/sms-gateway/{phone}`) می‌تواند با **توکن محدود به شماره** احراز هویت کند:
  `hex(HMAC-SHA256(SMS_FORWARDER_SECRET, "barpro-driver-v1:<normalized_phone>"))`
- مقدار `settings.SMS_FORWARDER_SECRET` پیش‌فرض در سورس `sms-forwarder-secure-key-2026` است؛ در production باید عوض شود.
- خطای احراز هویت با ساختار استاندارد `ErrorResponse` و `status: "error"` برگردانده می‌شود (`401`).

---

## ۲. وب‌هوک اصلی دریافت پیامک (`POST /sms-forwarder`)

### درخواست نمونه

```http
POST /api/v1/otp/sms-forwarder HTTP/1.1
Host: 87.107.160.251
Content-Type: application/json
X-OTP-Webhook-Token: <OTP_WEBHOOK_SECRET>
X-Driver-Phone: 09121234567
X-Device-Id: BarPro Terminal 01
User-Agent: BarPro-Forwarder-Android/1.0

{
  "event": "SMS_RECEIVED",
  "driver_phone": "09121234567",
  "sender": "20007777",
  "text": "کد ورود: 54321",
  "timestamp": 1728345678000,
  "device_id": "BarPro Terminal 01",
  "sim_slot": "SIM 1 (Sub #1)",
  "sim_index": 1
}
```

### هدرهای درخواست

| هدر | وضعیت | توضیحات |
|---|---|---|
| `Content-Type` | الزامی (canonical) | باید با `application/json` شروع شود، وگرنه `415`. مسیر `/sms-gateway` JSON یا form را می‌پذیرد. |
| `X-OTP-Webhook-Token` | الزامی | توکن سراسری `SMS_FORWARDER_SECRET` یا توکن محدود به شماره در مسیر شماره‌دار یا توکن هاب. |
| `X-Driver-Phone` | اختیاری | شمارهٔ راننده؛ همهٔ نمونه‌های این هدر و `phone`/`driver_phone` بدنه باید یکسان باشند، وگرنه `422`. |
| `X-Device-Id` | اختیاری | شناسهٔ دستگاه در بدنه (`device_id`)؛ سرور آن را فقط به `device_id` مدل نگاشت می‌کند. |
| `X-Timestamp` | اختیاری | برای replay protection؛ ثانیه یا میلی‌ثانیهٔ یونیکس، حداکثر اختلاف ۳۰۰ ثانیه با ساعت سرور. مقدار نامعتبر → `400`؛ قدیمی‌تر از ۵ دقیقه → `400`. |
| `X-Nonce` | اختیاری | برای replay protection؛ با `SETNX` در `rpa:nonce:<value>` با TTL ۳۰۰ ثانیه ثبت می‌شود؛ تکرار → `409 Conflict`. |
| `X-App-Role` | فقط از اپ Hub | اپ Hub مقدار `HUB` را می‌فرستد؛ این بک‌اند آن را برای منطق خاصی استفاده نمی‌کند ولی به‌عنوان هدر پذیرفته می‌شود. |

### بدنهٔ JSON و فیلدها

بدنه باید یک شیء JSON باشد (نه آرایه/رشته)؛ حداکثر اندازهٔ بدنهٔ خام **۶۴ کیلوبایت** (`MAX_PAYLOAD_BYTES = 64 * 1024`)، وگرنه `413`.

| فیلد | الزامی | الیاس‌های پذیرفته‌شده | محدودیت |
|---|---|---|---|
| `phone` | بله | `driver_phone`؛ در شیء `data` نیز `phone`/`driver_phone` | رشته غیرخالی، حداکثر ۵۰ کاراکتر، نرمال‌سازی شمارهٔ ایران (`09XXXXXXXXX`)؛ در غیر این صورت `422` |
| `text` | بله | `message`، `message_body`؛ در `data` نیز همان‌ها | غیرخالی، حداکثر ۲۰۰۰ کاراکتر |
| `sender` | بله | `phone_number`؛ در `data` نیز `sender`/`phone_number` | غیرخالی، حداکثر ۱۰۰ کاراکتر |
| `timestamp` | بله | `receivedTimestamp`؛ در `data` نیز `timestamp` | عدد صحیح مثبت (ثانیه یا میلی‌ثانیه؛ اندروید میلی‌ثانیه می‌فرستد) |
| `driver_id` | خیر | — | حداکثر ۱۰۰ کاراکتر |
| `document_id` | خیر | — | حداکثر ۱۰۰ کاراکتر |
| `attempt_id` | خیر | — | حداکثر ۱۰۰ کاراکتر |
| `sms_type` | خیر | — | حداکثر ۵۰ کاراکتر |
| `otp_code` | خیر | — | حداکثر ۲۰ کاراکتر (ورودی اختیاری؛ استخراج از متن انجام می‌شود) |
| `tracking_code` | خیر | — | حداکثر ۱۰۰ کاراکتر |
| `device_id` | خیر | — | حداکثر ۱۰۰ کاراکتر |
| `data` | خیر | — | شیء داخلی برای سازگاری؛ همان الیاس‌ها را می‌خواند |
| `event` | خیر (canonical: `SMS_RECEIVED`) | — | فقط `SMS_RECEIVED` پردازش پیامک است؛ `HEALTH_CHECK` مسیر جداگانه دارد؛ رویدادهای ناشناخته در بدنهٔ canonical به‌عنوان SMS پردازش می‌شوند |

**نکتهٔ هویت:** `validate_phone_identity` شماره‌های مسیر، هدر `X-Driver-Phone` (همهٔ نمونه‌ها)، `phone`، `driver_phone` و `data.phone`/`data.driver_phone` را با `normalize_iranian_phone` یکسان‌سازی می‌کند؛ هر مقدار نامعتبر → `422` و هر تناقض بین آن‌ها → `422 Conflicting driver phone identities`.

**فیلد `encrypted`:** این بک‌اند محلی فیلد `encrypted` را به‌طور خاص نمی‌پذیرد/رد نمی‌کند؛ Pydantic فیلدهای ناشناخته را نادیده می‌گیرد و اپ اندروید نیز `is_encryption_enabled=false` می‌فرستد (فیلد `encrypted` را نمی‌فرستد). پاکت رله `BP1#...` امضای HMAC-SHA256 دارد ولی محرمانگی محتوا ندارد.

### پاسخ‌های canonical

پاسخ‌های موفق (۲۰۰) از مدل `SmsForwarderCanonicalResponse` و بدون OTP خام هستند؛ شماره با الگوی `phone[:4] + "***" + phone[-4:]` ماسک می‌شود (مثلاً `0933***2137`):

```json
{
  "success": true,
  "status": "success",
  "phone": "0933***2137",
  "message": "OTP accepted",
  "otp_detected": true,
  "is_duplicate": false
}
```

- `duplicate`: `{"success": true, "status": "duplicate", "is_duplicate": true, ...}`؛ اپ اندروید `status: "duplicate"` را وقتی `success` انتظار دارد، تحویل موفق می‌داند.
- `no_otp`: `{"success": false, "status": "no_otp", "otp_detected": false, ...}` با پیام `"No valid 5- or 6-digit OTP detected in SMS text"`.
- `HEALTH_CHECK`: پس از احراز هویت، replay protection، بررسی Content-Type/حجم/JSON و تطبیق هویت، اگر `event == "HEALTH_CHECK"` باشد پاسخ `200` با `status: "ready"`، `success: true`، `otp_detected: false` و `message: "Server authentication and storage are ready."` برمی‌گردد؛ **هیچ کلید ولت، stream یا OTP نوشته نمی‌شود**. بدنهٔ درخواست می‌تواند فقط `{"event": "HEALTH_CHECK"}` باشد (اپ اندروید مجوزها را نیز به‌صورت شیء `permissions` می‌فرستد که در این بک‌اند نادیده گرفته می‌شود).

### کدهای وضعیت

| کد | شرایط | بدنه |
|---|---|---|
| `200 OK` | دریافت موفق، `duplicate` یا `no_otp` | `SmsForwarderCanonicalResponse` |
| `400 Bad Request` | JSON خراب، `X-Timestamp` نامعتبر/قدیمی (>۵ دقیقه) | `ErrorResponse` (`BAD_REQUEST`) |
| `401 Unauthorized` | توکن غایب/نادرست/خالی/متناقض یا secret سرور نامعتبر | `ErrorResponse` (`UNAUTHORIZED`) |
| `409 Conflict` | `X-Nonce` تکراری (replay) | `ErrorResponse` (`CONFLICT`) |
| `410 Gone` | OTP منقضی (`now - timestamp >= UTCMS_OTP_TTL_SECONDS`) در `process_and_store_otp` | `ErrorResponse` (`GONE`) |
| `413 Payload Too Large` | بدنهٔ خام بیش از ۶۴KB | `ErrorResponse` (`PAYLOAD_TOO_LARGE`) |
| `415 Unsupported Media Type` | `Content-Type` غیر `application/json` در canonical | `ErrorResponse` (`UNSUPPORTED_MEDIA_TYPE`) |
| `422 Unprocessable Entity` | خطای schema، شمارهٔ ایران نامعتبر، تناقض/نامعتبری هویت، زمان آیندهٔ بیش از ۹۰ ثانیه، خطای BP1 | `ErrorResponse` (`UNPROCESSABLE_ENTITY` یا `VALIDATION_ERROR`) |
| `429 Too Many Requests` | بیش از ۶۰ درخواست در دقیقه (کلید محدودیت: هدر `X-Driver-Id` یا IP کلاینت) | `ErrorResponse` (`RATE_LIMIT_EXCEEDED`) |
| `503 Service Unavailable` | خرابی ذخیره‌سازی/Redis (`STORAGE_FAILURE`) | `ErrorResponse` (`SERVICE_UNAVAILABLE`/`STORAGE_UNAVAILABLE`) |

نمونهٔ پاسخ خطای استاندارد:

```json
{
  "success": false,
  "status": "error",
  "error": "UNPROCESSABLE_ENTITY",
  "message": "Invalid payload schema: ...",
  "detail": "Invalid payload schema: ...",
  "phone": null,
  "otp_detected": false,
  "is_duplicate": false
}
```

---

## ۳. وب‌هوک رلهٔ GSM (`POST /sms-gateway`)

این مسیر پاکت رلهٔ `BP1#...` دریافتی از هاب (یا پیامک خام فالبک) را می‌پذیرد. **replay protection (`X-Timestamp`/`X-Nonce`) در این مسیر اعمال نمی‌شود** و محدودیت نرخ نیز روی آن نیست؛ احراز هویت با همان dependency سراسری/شماره‌دار است.

- بدنه می‌تواند `application/json` یا form باشد؛ حداکثر ۶۴KB (`413`).
- فیلدهای مبدأ: `from`، `sender`، `from_number`، یا `phone` (برای هویت)؛ متن: `text`، `message`، `content` یا `msg`؛ متن خالی → `422`. مبدأهای متناقض → `422`؛ هویت نامعتبر/متناقض → `422`.
- اگر متن با `BP1#` شروع شود (تشخیص NFKC و حذف فاصله‌ها/کاراکترهای کنترلی)، `verify_signed_envelope` اجرا می‌شود:
  - ساختار باید ۵ بخش `BP1#<phone>#<timestamp>#<code>#<signature>` باشد.
  - `phone` باید `09[0-9]{9}`، برابر `origin` نرمال‌شده، `timestamp` ۱ تا ۱۶ رقم، `code` کد ۵ یا ۶ رقمی یا `HEALTH_CHECK`/`TEST` و `signature` ۳۲ هگز کوچک باشد؛ وگرنه `422`.
  - امضای `HMAC-SHA256` با secret سراسری یا کلید مشتق‌شدهٔ `barpro-driver-v1:<phone>` بررسی می‌شود؛ نامعتبر → `401`.
  - `sms_received_at(timestamp)` اعتبار زمانی را بررسی می‌کند (`410` منقضی، `422` آیندهٔ بیش از ۹۰ ثانیه).
  - برای `code`های `HEALTH_CHECK`/`TEST` این بک‌اند محلی **`503 Probe receipt persistence unavailable; use the canonical BarPro gateway`** برمی‌گرداند (رسید probe فقط روی سرور canonical BarPro پایدار است).
  - هویت نهایی از `envelope_phone` می‌آید و باید با هویت بدنه/هدر یکسان باشد.
- اگر `BP1#` نباشد:
  - زمان‌های `timestamp`/`receivedTimestamp` (در صورت وجود) با `sms_received_at` بررسی می‌شوند؛ تعارض بین آن‌ها → `422`.
  - اگر متن با `BARPRO#` شروع شود، قالب `BARPRO#...` با ۳ یا ۵ بخش پارس می‌شود و شمارهٔ راننده در بخش ۱ یا ۲ استخراج و اعتبارسنجی می‌شود.
  - `origin`/`sender` اگر شمارهٔ ایران باشد باید با هویت یکسان باشد.
  - سپس `process_and_store_otp` با `received_at` محاسبه‌شده اجرا می‌شود (انقضا و پنجرهٔ زمانی اعمال می‌شود).
- پاسخ موفق:

```json
{
  "success": true,
  "status": "success",
  "phone": "0933***2137",
  "otp_detected": true,
  "is_duplicate": false,
  "received_at": 1728345678.0,
  "message": "OTP accepted by standalone vault"
}
```

- اگر OTP پیدا نشود: `success: false`, `status: "no_otp"`, `otp_detected: false`؛ اگر خرابی ذخیره‌سازی: `503`.

**ادراک با اپ Hub:** `SmsForwarderClient.relayGatewaySms` پاکت را با فیلدهای `from` و `text` به `/api/v1/otp/sms-gateway` می‌فرستد و برای OTP کد `status: "success"`، برای `HEALTH_CHECK` کد `health_acknowledged` و برای `TEST` کد `probe_acknowledged` را انتظار دارد. این بک‌اند محلی برای OTP فقط `status: "success"` و برای probeها `503` برمی‌گرداند؛ بنابراین probe از هاب تا زمان پیاده‌سازی رسید روی `BarPro-main` شکست‌خورده می‌ماند.

---

## ۴. کنترل اختلاف زمان و ساعت (Clock Skew & DST)

- **سرور (این بک‌اند):** `sms_received_at(value, now)`:
  - اگر `value` نباشد (None)، زمان فعلی برگردانده می‌شود (سازگاری با پیامک سادهٔ احراز‌شده).
  - مقدار باید عدد متناهی مثبت باشد؛ میلی‌ثانیه با `> 100_000_000_000` به ثانیه تقسیم می‌شود؛ مقدار نامعتبر → `422`.
  - زمان آیندهٔ بیش از ۹۰ ثانیه → `422 SMS timestamp is in the future`.
  - `now - timestamp >= UTCMS_OTP_TTL_SECONDS` (پیش‌فرض ۱۸۰ ثانیه) → `410 SMS OTP has expired`.
  - زمان پذیرفته‌شده `min(timestamp, now)` است؛ **زمان اصلی پیامک جایگزین نمی‌شود** و پنجرهٔ آینده/گذشته را طولانی‌تر از TTL نمی‌کند.
- **گوشی (اندروید):** `BarProContract.isTimestampAcceptable` پنجرهٔ TTL ۳۰۰ ثانیه و اسکیو آیندهٔ ۳۰ ثانیه دارد؛ `ServerClock` اختلاف ساعت را از هدر `Date` پاسخ سرور می‌گیرد، در `SharedPreferences` ذخیره می‌کند و برای درخواست‌های بعدی به کار می‌برد. در آزمون `ProductionFixesVerificationTest` اختلاف ۱ ساعتهٔ ساعت دستگاه (شبیه‌سازی DST) با `ServerClock` جبران می‌شود؛ در این بک‌اند محلی جبران ۱ ساعتهٔ جداگانه‌ای وجود ندارد و فقط پنجرهٔ ۹۰ ثانیهٔ آینده و TTL ۱۸۰ ثانیه اعمال می‌شود.
- هدر `X-Timestamp` برای replay protection در canonical: اختلاف مطلق با `time.time()` بیش از ۳۰۰ ثانیه → `400`؛ ثانیه یا میلی‌ثانیه (با `> 1e11` تبدیل) پذیرفته می‌شود.

---

## ۵. قاعدهٔ طول کد OTP (یک قاعده در کل مسیر)

طول کد در **همهٔ** مراحل یکی است: ورود پیامک (`extract_utcms_otp` / `process_and_store_otp`)، ولت Redis، `wait_for_otp`، تزریق در صفحهٔ UTCMS و لاگ امنیتی. این قاعده در `backend/app/schemas/rpa.py` تعریف شده است:

```python
OTP_LENGTHS = (5, 6)          # ۶ رقم: تولید UTCMS · ۵ رقم: فرمت قدیمی شهرداری
def is_valid_otp(code) -> bool
```

- هر کدی که در ولت ذخیره می‌شود، همان کد قابل مصرف است؛ «ذخیرهٔ ۶ رقمی و انتظار برای ۵ رقمی» وجود ندارد.
- کد ۴ رقمی، ۷ رقمی و غیررقمی در هر مرحله (اعتبارسنجی، ذخیره، انتظار و لاگ) رد می‌شود.
- **سمت گوشی:** `OtpExtractor` حالا کد **۵ رقمی دارای برچسب/کلیدواژهٔ OTP** را نیز استخراج می‌کند و قالب‌های قدیمی ۶ رقمی حفظ شده‌اند؛ `SmsParserTest` این رفتار را آزموده است. کد ۴/۷/۸ رقمی به‌عنوان OTP پذیرفته نمی‌شود (اگرچه پاکت `BP1` ساختار ۴ تا ۸ رقمی را در `SmsFallbackEnvelope` می‌پذیرد؛ سرور فقط ۵/۶ را می‌پذیرد).
- استخراج بافت‌دار: کلیدواژه‌های «کد تایید/تأیید/تائید»، «کد ورود»، «رمز یکبار مصرف»، «کد فعالسازی»، «کد امنیتی»، «کد اعتبارسنجی»، «کد احراز» و «OTP»؛ حداکثر ۶۰/۴۰ نویسهٔ غیررقمی بین کلیدواژه و کد.
- استخراج مستقل فقط اگر متن بافت حمل‌ونقل/سوخت/بارنامه داشته باشد و **دقیقاً یک** عدد ۵ یا ۶ رقمی در متن باشد؛ پیام‌های تأیید بارنامه بدون کلیدواژهٔ OTP رد می‌شوند (`رهگیری`، `ردیابی`، `شماره بارنامه`، `ثبت شد`، `صادر شد`، ...).
- فیلتر بانکی/تبلیغاتی: شماره‌های `5000`/`9000` فقط با کلیدواژهٔ صریح حمل‌ونقل مجازند؛ `رمز دوم` رد می‌شود؛ سرشماره‌های بانکی/تبلیغاتی در `is_ignored_sender`/`isBankOrAdContent` فیلتر می‌شوند.
- پاکت `BP1#...` از استخراج عمومی OTP مستثنی است و فقط در مرز تأیید امضا استخراج می‌شود.
- `status == "duplicate"` یعنی تحویل انجام شده است؛ ارسال دوبارهٔ همان پیامک (دکمهٔ «استعلام») شکست نیست.

### ذخیره‌سازی و idempotency

- **ولت:** کلید `rpa:otp:{correlation_key}` (اگر `document_id` داده شود `phone:document_id`، وگرنه `phone`)؛ TTL پیش‌فرض `UTCMS_OTP_TTL_SECONDS=180` ثانیه (`settings`)، سقف مؤثر با `received_at + TTL - now` (حداقل ۱ ثانیه) محاسبه می‌شود؛ payload شامل `otp`، `phone`، `document_id`، `driver_id`، `timestamp`، `stored_at` و `ttl` است.
- **Idempotency:** fingerprint = `SHA-256(phone + ":" + sender + ":" + normalized_text + ":" + otp)`؛ کلید `rpa:otp:idempotency:{fingerprint}`؛ TTL پیش‌فرض `IDEMPOTENCY_TTL_SECONDS=120` ثانیه، و در صورت وجود `received_at` برابر `max(120, effective_ttl + 90)`؛ پیامک تکراری در این پنجره `duplicate` برمی‌گرداند و ولت را دوباره نمی‌نویسد.
- **Stream:** `rpa:otp:stream` با گروه `rpa_workers` و payload `{event: UTCMS_OTP_RECEIVED, correlation_key, phone, document_id, driver_id, otp, timestamp}` (میلی‌ثانیه)؛ خطای stream در پاسخ `STORAGE_FAILURE`/`503` برمی‌گردد و نشانهٔ duplicate نوشته نمی‌شود.
- **Pub/Sub:** کانال `rpa:otp:channel:{correlation_key}` (و کانال شماره در صورت وجود `document_id`)؛ `wait_for_otp` با `getdel`/حذف، بازبینی پس از subscribe برای بستن پنجرهٔ race، اعتبارسنجی `is_valid_otp` و بازگشت `OtpWaitResult` (منبع `vault_cache`، `pubsub_fastpath` یا `vault_race_recheck`)؛ در نبود Redis واقعی، `RedisManager` حافظهٔ درون‌فرایندی دارد.
- **پاکت BP1 و انقضا:** `verify_signed_envelope` نیز `sms_received_at` را صدا می‌زند؛ `process_and_store_otp` همچنین اگر `received_at` بدهد انقضا را بررسی می‌کند (`410`).

---

## ۶. مسیر `RpaWebhookHandler` (سازگاری قدیمی، مستقیم پایتون)

`RpaWebhookHandler.handle_sms_forwarder(headers, body)` برای فراخوانی مستقیم پایتون و آزمون‌های قدیمی حفظ شده است:

- احراز هویت فقط با `X-Forwarder-Secret`/`X-Webhook-Token`/`X-OTP-Webhook-Token` (نه `X-Gateway-Secret`)؛ replay با `X-Timestamp`/`X-Nonce`؛
- schema با `SmsForwarderPayload` (بدون محدودیت ۲۰۰۰ کاراکتر `text`، فقط غیرخالی)؛
- **`received_at` را به `process_and_store_otp` نمی‌دهد**؛ بنابراین پنجرهٔ انقضا/آیندهٔ `sms_received_at` در این مسیر مستقیم اجرا نمی‌شود (فقط `sms_received_at` در `verify_signed_envelope` برای BP1 اجرا می‌شود)؛
- پاسخ `SmsForwarderResponse` شامل `extracted_code` و `otp_code` (کد خام) است؛ برخلاف مسیر canonical که کد را برنمی‌گرداند؛
- خروجی خطاها با کلیدهای `status/success/error/message` است، نه ساختار کامل `ErrorResponse`.

---

## ۷. متغیرهای محیطی (Settings)

| متغیر | پیش‌فرض | توضیح |
|---|---|---|
| `SMS_FORWARDER_SECRET` | `sms-forwarder-secure-key-2026` | کلید مشترک وب‌هوک؛ در production باید غیر placeholder و حداقل ۱۶ کاراکتر باشد |
| `UTCMS_OTP_TTL_SECONDS` | `180` | TTL ولت و پنجرهٔ انقضای OTP (ثانیه) |
| `UTCMS_OTP_WAIT_TIMEOUT_SECONDS` | `90` | مهلت پیش‌فرض `wait_for_otp` (ثانیه) |
| `IDEMPOTENCY_TTL_SECONDS` | `120` | پنجرهٔ حذف تکراری (ثانیه) |
| `DRIVER_LOCK_TTL_SECONDS` | `120` | TTL قفل اجرای راننده |
| `REDIS_URL` | `redis://localhost:6379/0` | آدرس Redis (در مدیر حافظه‌ای فعلی استفاده نمی‌شود) |
| `ENVIRONMENT` | `development` | در `production` مستندات OpenAPI خاموش و placeholderها رد می‌شوند |

---

## ۸. محدودیت‌ها و شکاف‌های شناخته‌شدهٔ این بک‌اند محلی

- مسیرهای `bootstrap/challenge`، `bootstrap/prove`، `bootstrap/poll`، `enroll` و `hub-enroll` در این مخزن وجود ندارند؛ در `BarPro-main` پیاده‌سازی شده‌اند.
- این بک‌اند هدرهای `X-OTP-Hub-Signature`/`X-OTP-Hub-Device`/`X-OTP-Hub-Timestamp`/`X-OTP-Hub-Nonce` (توکن `HUB1_...`) را بررسی نمی‌کند؛ پذیرش رلهٔ هاب محدود به دستگاه روی `/sms-gateway` نیازمند `BarPro-main` یا مسیر شماره‌دار است.
- `SMS_PROBE_STATUS` و `OTP_RECEIPT_STATUS` (رسیدهای خواندنی اپ) در این بک‌اند پیاده‌سازی نشده‌اند؛ `checkSmsProbeReceipt` و `checkOtpReceipt` اپ در این سرور به پاسخ معتبر نمی‌رسند.
- رلهٔ probe (`HEALTH_CHECK`/`TEST`) از هاب در `/sms-gateway` عمداً `503` می‌دهد؛ رسید واقعی probe فقط روی سرور canonical BarPro پایدار است.
- `RpaWebhookHandler.handle_sms_forwarder` (مسیر مستقیم) `received_at` را اعمال نمی‌کند و پنجرهٔ انقضا را دور می‌زند.
- `RedisManager` در سورس فعلی حافظهٔ درون‌فرایندی است (وابستگی `redis` import نشده)؛ آزمون `backend/tests` روی این مک به دلیل نبود `fastapi`/`pydantic` اجرا نمی‌شود و فقط `py_compile`-clean است.
- `encrypted` در این بک‌اند نادیده گرفته می‌شود؛ `BarPro-main` ممکن است آن را با `422` رد کند (خارج از سورس این مخزن).

سند کامل بررسی، شواهد و وضعیت اصلاحات: [OTP_RECEIVE_SEND_AUDIT_2026-12-06.fa.md](OTP_RECEIVE_SEND_AUDIT_2026-12-06.fa.md)
