> **وضعیت پس از audit — بازبینی 2026-12-19 (سورس 2.5.1، کامیت `5569b2b`):**
> - **رفع‌شده:** بند ۴-۱ (کد ۵ رقمی): `OtpExtractor` اکنون کد ۵ رقمی دارای برچسب/کلیدواژهٔ OTP را استخراج می‌کند و قالب‌های قدیمی ۶ رقمی حفظ شده‌اند؛ `SmsParserTest`/`DriverForwardingStrategyTest` این رفتار را پوشش می‌دهند. `SmsFallbackEnvelope.parse` هنوز ساختار ۴ تا ۸ رقمی را می‌پذیرد ولی مولد اپ فقط ۵/۶ رقمی، `TEST` و `HEALTH_CHECK` می‌سازد و سرور ۵/۶ را می‌پذیرد.
> - **هنوز باز در بک‌اند محلی:** بند ۴-۲: بک‌اند محلی `X-OTP-Hub-Signature` را بررسی نمی‌کند؛ توکن `HUB1_...` فقط با سرور تولیدی `BarPro-main` یا تطبیق تصادفی با secret پذیرفته می‌شود و `/sms-gateway` مسیر شماره‌دار ندارد (اپ Hub اکنون درخواست‌های `HUB1_...` را امضا می‌کند و OTP مستقیم را به `/sms-forwarder` می‌فرستد). بند ۴-۳: probe رله‌شده از هاب در `/sms-gateway` این بک‌اند عمداً `503` می‌دهد. بند ۴-۴: `checkSmsProbeReceipt`/`SMS_PROBE_STATUS` و `checkOtpReceipt`/`OTP_RECEIPT_STATUS` در اپ پیاده‌سازی شده‌اند ولی در بک‌اند محلی مسیر ندارند. بند ۴-۵: `RpaWebhookHandler.handle_sms_forwarder` هنوز `received_at` را به `process_and_store_otp` نمی‌دهد. `LogSanitizer` هنوز الگوی `\d{4,8}` دارد و `SmsNotificationListener` رکورد آن با `simSlot = "Notification Listener"` اکنون `SKIPPED` ثبت می‌شود (مدرک سیم‌کارت نیست).
> - **سند زیر snapshot تاریخ ۲۰۲۶-۱۲-۰۶ است؛** اعداد و ادعاهای آن دربارهٔ کد ۵ رقمی/موارد باز باید با این یادداشت خوانده شود.


# بررسی عمیق مسیر دریافت و ارسال OTP — SMS-Forwarder-Pro

تاریخ بررسی: ۲۰۲۶-۱۲-۰۶ · دامنه: از `SmsReceiver` روی گوشی تا `wait_for_otp` و تزریق در پورتال UTCMS.

## ۱. خلاصه

مسیر OTP در سه نقطه قطع می‌شد و هر سه نقطه با هم، تفاوت بین «کد ذخیره شده» و «کد قابل استفاده» را می‌ساختند:

1. **کد ۶ رقمی تولید، ولی فقط کد ۵ رقمی مصرف می‌شد.** گوشی تنها کد ۶ رقمی را استخراج و ارسال می‌کند (`OtpExtractor`)، سرور هر دو را ذخیره می‌کند (`validate_otp`)، اما `wait_for_otp` و مدیر Playwright فقط `len == 5` را قبول می‌کردند. یعنی در تولید، OTP در Redis ذخیره می‌شد و همان‌جا دور ریخته می‌شد و نتیجه همیشه `OTP_TIMEOUT` / `NEEDS_REVIEW` بود.
2. **تحویل تکراری به سرور «شکست» گزارش می‌شد.** سرور برای ارسال مجدد همان پیامک `status: "duplicate"` برمی‌گرداند، ولی کلاینت اندروید فقط `status == "success"` را موفق می‌دانست؛ پس دکمهٔ «استعلام و ارسال» در عمل همیشه خطا نشان می‌داد.
3. **پایش سلامت سرور هیچ‌وقت تأیید نمی‌شد.** `checkHealth()` بدنهٔ `{"event":"HEALTH_CHECK"}` را به مسیر ورود پیامک می‌فرستد که `text/sender/timestamp` می‌خواهد (۴۲۲) و پاسخ `status: "ready"` را انتظار دارد که هیچ مسیری برنمی‌گرداند؛ نتیجه: داشبورد همیشه «قطع ارتباط» و نوتیفیکیشن تکرارشونده.

سه مورد بالا اصلاح شد. موارد ۲ تا ۸ بخش «باز است» نیاز به تصمیم شما یا تغییر در سرور اصلی BarPro دارند.

## ۲. زنجیرهٔ واقعی OTP

```
SMS (کد ۶ رقمی از 7777000982)
  └─ SmsReceiver.kt:38-96      whitelist + timestamp با ServerClock
     └─ SmsForwardRepository.captureIncomingSms:813
        ├─ استخراج OTP (OtpExtractor.kt)  ← تنها دروازهٔ سمت گوشی
        ├─ outbox رمزنگاری‌شده v2 در Room
        └─ transmitClaimedLog:447
           ├─ HTTP: SmsForwarderClient.forwardMessage → /api/v1/otp/sms-forwarder
           │   └─ rpa.py ingest_sms_forwarder → otp_vault.process_and_store_otp
           │      └─ Redis: rpa:otp:{phone} + Stream + Pub/Sub
           └─ GSM fallback: SmsFallbackEnvelope «BP1#...» → هاب → /api/v1/otp/sms-gateway
                 └─ wait_for_otp (Redis vault یا Pub/Sub) → _fill_otp_value → کلیک نهایی UTCMS
```

## ۳. اصلاح شد

### ۳-۱. کد ۶ رقمی ذخیره می‌شد ولی هرگز مصرف نمی‌شد (بحرانی)

- **علامت:** در لاگ سرور `otp_stored` با کد ۶ رقمی، و چند ثانیه بعد `WAIT_OTP_TIMEOUT` برای همان گوشی؛ بارنامه به `NEEDS_REVIEW` می‌رفت.
- **علت:** یک قاعدهٔ طول OTP در چهار جای سرور تکرار شده بود و یکی از آن‌ها قدیمی مانده بود:
  - `otp_vault.py` → `validate_otp` هر دو حالت ۵ و ۶ را قبول می‌کرد.
  - `redis.py:396,426,461,489` → فقط `len(otp) == 5`.
  - `waybill_enhanced.py:125,163,189` → فقط `len(code) == 5`.
- **اصلاح:** یک قاعدهٔ واحد `OTP_LENGTHS = (5, 6)` و `is_valid_otp()` در `schemas/rpa.py:6-16`، و استفادهٔ آن در `otp_vault`, `redis.py`, `waybill_enhanced.py`, `logging.py`. کد ۴ و ۷ رقمی همچنان رد می‌شود.
- **اثر جانبی اصلاح‌شده:** `logging.py:53` قبلاً در لاگ امنیتی برای کد ۶ رقمی `otp_valid=False` می‌نوشت (گمراه‌کننده در همان диагностиک).

### ۳-۲. پاسخ `duplicate` به‌عنوان شکست ارسال (بالا)

- **علامت:** «استعلام موفق و ارسال شد» هیچ‌وقت دیده نمی‌شد؛ پیام «خطا در استعلام یا ارسال» با وجود اینکه سرور کد را داشت.
- **علت:** `queryAndSendOtpForServer` همان پیامک را دوباره به سرور می‌فرستد؛ `process_and_store_otp` آن را تکراری تشخیص می‌دهد و `status="duplicate"` برمی‌گرداند. در `SmsForwarderClient.post` شرط پذیرش دقیقاً `status == expectedStatus` بود.
- **اصلاح:** `SmsForwarderClient.kt:317-321` — وقتی `expectedStatus == "success"` است، `status == "duplicate"` هم تحویل موفق حساب می‌شود (کد در `otp_detected` هنوز باید true باشد). مسیرهای probe تغییری نکردند.

### ۳-۳. پایش سلامت با قرارداد ناسازگار (بالا)

- **علامت:** «قطع ارتباط» دائمی در داشبورد، هشدارهای تکراری `ServerHealthNotifier`، و heartbeat هاب که هیچ‌وقت موفق نمی‌شد.
- **علت:** `SmsForwarderClient.checkHealth` بدنهٔ `{"event":"HEALTH_CHECK", "permissions":{...}}` می‌فرستد و `status == "ready"` می‌خواهد؛ سرور این بدنه را با ۴۲۲ رد می‌کرد (فیلد `text` اجباری) و هیچ مسیری `ready` برنمی‌گرداند.
- **اصلاح:** `rpa.py:231-245` — بلافاصله بعد از احراز هویت و یکسان‌سازی هویت، `event == "HEALTH_CHECK"` پاسخ کانونیک `status="ready"` می‌دهد بدون هیچ نوشتن در Redis، Stream یا Pub/Sub و بدون ساخت OTP. این همان چیزی است که `BarProContractTest` از قبل انتظار داشت.

### ۳-۴. دادهٔ تست درون‌برنامه‌ای که خودش را رد می‌کرد

- **علامت:** چهار «نمونهٔ آمادهٔ تست» در دیالوگ شبیه‌سازی، سه‌تای آن‌ها ذاتاً فیلتر می‌شدند.
- **علت:** دو نمونه کد ۵ رقمی داشتند (`۳۹۱۸۲`, `۴۸۲۹۱`) که `OtpExtractor` رد می‌کند، و دو نمونهٔ دیگر فرستندهٔ غیرهماهنگ (`982000100`, `+989120000000`).
- **اصلاح:** `TestSmsDialog.kt` — کدها به ۶ رقم و فرستنده‌ها به شماره‌های هماهنگ‌شده (`10008545`, `BAR PRO`, `10001234`, `30001923`) تغییر کردند تا هر نمونه همان چیزی را نشان دهد که برچسبش می‌گوید.

## ۴. باز است — نیاز به تصمیم یا تغییر در سرور اصلی

### ۴-۱. کد ۵ رقمی (فرمت قدیمی شهرداری) هیچ‌وقت از گوشی خارج نمی‌شود

- `OtpExtractor.kt:19,21` فقط `[0-9]{6}` را می‌گیرد و آزمون‌ها این را عمدی می‌دانند (`SmsParserTest.kt:70-74`: «4, 5, 7, 8-digit numbers must NOT be treated as OTPs»).
- در مقابل، `ARCHITECTURE.md:14` می‌گوید «۵ یا ۶ رقمی»، `README.md:185` می‌گوید «کد ۵ رقمی»، و سرور هر دو را قبول می‌کند (`otp_vault.extract_utcms_otp` با `\d{5,6}`).
- **نتیجه:** اگر UTCMS کد ۵ رقمی بفرستد، پیامک با «این پیامک کد OTP معتبر برای بارپرو ندارد» کنار گذاشته می‌شود و هیچ ارسالی رخ نمی‌دهد.
- **تصمیم لازم:** یا سیاست «فقط ۶ رقم» را در مستندات/README اصلاح کنید، یا `OtpExtractor` را به ۵ یا ۶ باز کنید (با به‌روزرسانی سه assertion در `SmsParserTest.kt` و `DriverForwardingStrategyTest.kt:260`).

### ۴-۲. هابِ دارای مجوز دستگاه‌محور (`HUB1_...`) هرگز نمی‌تواند رله کند

- نصب هاب، توکن `HUB1_...` و مسیر `/api/v1/otp/sms-forwarder` می‌دهد (`HubInstallContract.kt:67-70`) و هر درخواست را با `X-OTP-Hub-Signature` امضا می‌کند (`HubRequestAuth.kt:16-38`).
- سرور فقط `SMS_FORWARDER_SECRET` سراسری یا توکن محدود به شماره را می‌پذیرد (`rpa.py:106-126`) و مسیر `resolveGatewayUrl` هم شماره را حذف می‌کند (`SmsForwarderClient.kt:196-212`)؛ نتیجه ۴۰۱ برای هر رلهٔ هابِ دستگاه‌محور.
- **نتیجه:** سناریوی «راننده اینترنت ندارد → پیامک به هاب → هاب به سرور» با هابِ استاندارد (device-scoped) کار نمی‌کند؛ فقط هابی که `SMS_FORWARDER_SECRET` سراسری داشته باشد رله می‌کند.
- **راه‌حل:** یا سرور باید `HUB1_...`/`X-OTP-Hub-Signature` را روی `/sms-gateway` بپذیرد، یا هاب باید مسیر شماره‌دار را حفظ کند.

### ۴-۳. رلهٔ probe (HEALTH_CHECK/TEST) از هاب همیشه شکست می‌خورد

- کلاینت برای probe انتظار `health_acknowledged` / `probe_acknowledged` دارد (`SmsForwarderClient.kt:241-247`)، ولی گیت‌وی این مخزن عمداً ۵۰۳ می‌دهد (`rpa.py:552-558`, آزمون `test_inbound_sms_relay_and_shortcodes.py:89-93`).
- **نتیجه:** پیامک سلامتِ راننده که از مسیر GSM به هاب رسیده، تأیید نمی‌شود؛ لاگ `FAILED` می‌ماند و worker تا ۵ بار دوباره تلاش می‌کند. سرور «آنلاین بودن راننده» را نمی‌بیند.

### ۴-۴. `checkSmsProbeReceipt` نه مسیر سرور دارد و نه فراخوان

- `SmsForwarderClient.kt:181-194` رویداد `SMS_PROBE_STATUS` را به مسیری می‌فرستد که در این مخزن وجود ندارد؛ در کل کد هیچ فراخوانی ندارد. کد مرده و گمراه‌کننده است (یا باید حذف شود یا سرور آن را پیاده کند).

### ۴-۵. هاندلر قدیمی، انقضای OTP را بررسی نمی‌کند

- `RpaWebhookHandler.handle_sms_forwarder` (در `rpa.py`) `process_and_store_otp` را بدون `received_at` صدا می‌زند؛ پس `sms_received_at` اجرا نمی‌شود و OTP منقضی پذیرفته می‌شود. مسیر HTTP این را بررسی می‌کند. آزمون‌های پایپ‌لاین با timestamp سال ۲۰۲۴ فقط به همین دلیل پاس می‌شوند.

## ۵. موارد پایین‌تر (پاک‌سازی/پایداری)

- **`LogSanitizer.kt:13-18,29-31`**: نام و توضیح «۵ رقمی» است ولی الگو `\d{4,8}` است؛ یعنی هر عدد ۴ تا ۸ رقمی (شماره بارنامه، سال، کد رهگیری) در متن ذخیره‌شده و در UI به `***` تبدیل می‌شود. سیاست درست است، مستند و نام متغیر نه.
- **`SmsNotificationListener.kt:44`**: زمان `sbn.postTime` بدون `ServerClock.resolveSmsArrivalTimestamp` استفاده می‌شود؛ برای هاب (که مسیر notification مجاز است) می‌تواند timestamp را ۱ ساعت جلو/عقب بدهد.
- **`SmsFallbackEnvelope.kt:19,40`** طول `[0-9]{4,8}` را امضا/پارس می‌کند ولی سرور `[0-9]{5,6}` را (`rpa.py:296`)؛ پاکت ۴/۷/۸ رقمی روی گوشی ساخته می‌شود و سرور ۴۲۲ می‌دهد.
- **`SmsForwardRepository.kt:693`**: اگر callback تحویل برسد ولی PDU قابل‌پارس نباشد، `false` برمی‌گردد؛ لاگ در `SMS_DISPATCHED` می‌ماند و worker پیامک را دوباره می‌فرستد (هزینهٔ تکراری).
- **`SmsForwardRepository.kt:368`**: در بدترین حالت تا ۵ بار همان OTP با GSM دوباره ارسال می‌شود اگر رسید تحویل نرسد.
- **`SmsForwardRepository.kt:517-522`**: پیامک تأیید بارنامه (کد رهگیری بدون OTP) عمداً کنار گذاشته می‌شود؛ در نتیجه `smsType`/`trackingCode` هرگز به سرور نمی‌رسد و فقط از DOM گرفته می‌شود. اگر سرور به آن نیاز دارد، این یک شکاف است.
- **`MainViewModel.kt:694-704`**: `requireTransmissionAuthority` برای «پیامک قدیمی/تنظیمات خاموش» `CancellationException` پرتاب می‌کند؛ نتیجه در UI بی‌صدا گم می‌شود (نه نتیجه، نه خطا) و اپراتور فقط «هیچ اتفاقی» می‌بیند.
- **ساعت دستگاه:** سرور `timestamp > now + 90` را ۴۲۲ می‌دهد (`otp_vault.sms_received_at`) در حالی که گوشی تا ±۱ ساعت را با `IRAN_DST_OFFSET_MS` مجاز می‌داند؛ پل بین این دو فقط هدر `Date` پاسخ است. اگر پروکسی هدر `Date` را حذف کند، گوشی با ساعت ۱ ساعت خطا هیچ OTP تحویل نمی‌دهد.

## ۶. فایل‌های تغییر‌یافته

| فایل | تغییر |
| --- | --- |
| `backend/app/schemas/rpa.py` | `OTP_LENGTHS` + `is_valid_otp()` |
| `backend/app/services/otp_vault.py` | `validate_otp` روی قاعدهٔ واحد |
| `backend/app/core/redis.py` | `wait_for_otp` کد ۵ یا ۶ را مصرف می‌کند |
| `backend/app/automation/waybill_enhanced.py` | تزریق OTP ۵ یا ۶ در صفحه |
| `backend/app/core/logging.py` | `otp_valid` درست در لاگ امنیتی |
| `backend/app/api/v1/endpoints/rpa.py` | پاسخ `ready` برای probe سلامت |
| `app/.../network/SmsForwarderClient.kt` | پذیرش `duplicate` به‌عنوان تحویل موفق |
| `app/.../ui/screens/TestSmsDialog.kt` | نمونه‌های تست قابل‌پارس |
| `app/src/test/.../BarProContractTest.kt` | آزمون جدید برای رسید تکراری |
| `backend/tests/*` | سه آزمون جدید (۶ رقمی در wait/RPA، probe سلامت) |

## ۷. چه چیزی اجرا شد

- `./gradlew :app:testDriverDebugUnitTest :app:testHubDebugUnitTest` روی `BarProContractTest`, `GatewayAcknowledgementTest`, `SmsParserTest`, `DriverForwardingStrategyTest` → **BUILD SUCCESSFUL** (فلیورهای Driver و Hub؛ آزمون جدید رسید تکراری پاس شد: ۱۶ آزمون، ۰ خطا).
- زنجیرهٔ پایتون با import واقعی ماژول‌ها (به‌جز `pydantic`/`fastapi` که روی این مک‌نصب نیستند) اجرا شد: کد ۶ رقمی از vault خوانده و در صفحه تزریق شد، کد ۵ رقمی همچنان کار می‌کند، کد ۴ رقمی رد می‌شود.
- **اجرا نشد:** مجموعهٔ `backend/tests` با pytest، چون `fastapi`/`pydantic` روی این مک نصب نیستند و نصب آن‌ها نیاز به شبکه دارد. سه آزمون جدید پایتون و شاخهٔ `ready` فقط با بازبینی و `py_compile` تأیید شده‌اند، نه با اجرا.
