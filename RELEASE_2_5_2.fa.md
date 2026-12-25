# فورواردر بارپرو ۲٫۵٫۲ — رفع هشدار قطعی تکراری، Heartbeat تکراری و مهلت Probe پیامک (2026-12-25)

نسخهٔ **2.5.2** (`versionCode=21`) بر پایهٔ کامیت `89f8cb2f019dc1d9daa00bf3f3ebd150f768b0d4` ساخته، امضا و به‌صورت عمومی روی GitHub با تگ/انتشار `v2.5.2` منتشر شده است و جای انتشار قدیمی `v2.1.15` (کد ۱۸) را به‌عنوان Latest می‌گیرد.

## علت ریشه‌ای و اصلاحات

گزارش میدانی رانندگان شامل هشدار تکراری «قطع اتصال به سرور» با «خطاهای متوالی: ۲ بار» و طولانی شدن/ناموفق شدن تست مسیر پیامک بود. ریشه‌ها و اصلاحات ۲٫۵٫۲:

- **شمارش و هشدار تکراری قطعی اتصال (`ServerHealthMonitor.kt`):**
  - به‌روزرسانی وضعیت با `stateLock` سریال شد تا دو گزارش خطای هم‌زمان (مثلاً heartbeat و خطای ارسال) وضعیت را هم‌زمان نخوانند/بازنویسی نکنند.
  - خطاهای پشت‌سرهم یک پروفایل در بازهٔ ۳۰ ثانیه‌ای (`FAILURE_DEBOUNCE_WINDOW_MS = 30_000`) به‌عنوان «یک رخداد قطعی» شمرده می‌شوند؛ در نتیجه دو خطای سریع متوالی `consecutiveFailures` را به ۲ نمی‌رسانند و هشدار زودهنگام/تکراری نمی‌دهند.
  - خطاهای مستمر که با فاصلهٔ ≥۳۰ ثانیه ادامه دارند همچنان شمارش و هشدار را پس از رسیدن به آستانه فعال می‌کنند؛ و برای یک رخداد فعال، اعلان قطعی فقط یک‌بار نمایش داده می‌شود.
  - پس از موفقیت (`recordSuccess`)، شمارنده و پنجرهٔ debounce صفر می‌شوند تا رخداد بعدی مستقل باشد.
- **جلوگیری از راه‌اندازی و Heartbeat تکراری سرویس (`ServerHealthMonitor.kt` / `SmsForwarderService.kt`):**
  - `startPeriodicMonitoring` با `periodicLock` محافظت شد و پارامتر `restartIfActive` (پیش‌فرض `true`) گرفت.
  - `SmsForwarderService.onStartCommand` اکنون با `restartIfActive = false` فراخوانی می‌کند؛ بنابراین شروع‌های مکرر سرویس توسط اندروید (از جمله `START_STICKY` یا `startService`های تکراری) حلقهٔ پایش فعال را cancel/restart نمی‌کنند و باعث پخش موجی از heartbeatهای فوری تکراری (و در نتیجه خطاهای پشت‌سرهم) نمی‌شوند.
  - `stopPeriodicMonitoring` نیز با `periodicLock` همگام شد.
- **پیام‌های دقیق HTTP 502/504 (`SmsForwarderClient.kt` / `ServerHealthNotifier.kt`):**
  - `502` پیام «سرور مرکزی موقتاً در حال راه‌اندازی مجدد یا بروزرسانی است (HTTP 502).» و `504` پیام «پاسخ سرور مرکزی با تاخیر مواجه شد (HTTP 504).» می‌گیرد؛ سایر `5xx` کد HTTP را در پیام نشان می‌دهند.
  - `ServerHealthNotifier` دیگر `502`/`504` را به پیام عمومی «خطای داخلی سمت سرور» تبدیل نمی‌کند و متن دقیق را عبور می‌دهد.
- **مهلت و پایداری Polling تست پیامک راننده (`SmsForwardRepository.kt`):**
  - `testDriverSmsRoute` به‌جای ۶ بار poll با فاصلهٔ ۲ ثانیه و سقف ۲۰ ثانیه، اکنون تا **۲۵ بار با فاصلهٔ ۳ ثانیه (سقف ۷۵ ثانیه)** رسید ارسال را بررسی می‌کند (`DEFAULT_SMS_PROBE_POLL_DELAY_MS=3000`، `DEFAULT_SMS_PROBE_MAX_POLLS=25`، `DEFAULT_SMS_PROBE_TIMEOUT_MS=75000`).
  - خطاهای شبکه‌ای گذرا و پاسخ‌های `5xx` قابل‌بازتلاش (مانند `502`) باعث توقف فوری poll نمی‌شوند و poll تا سقف زمانی ادامه می‌یابد؛ فقط پاسخ HTTP نامعتبر و غیرقابل‌بازتلاش (غیر از ۲۰۰) زودتر برمی‌گردد.
- **تست‌ها و نسخه:** افزودن `DriverHeartbeatAndProbeReliabilityTest.kt` (۶ تست) و به‌روزرسانی انتظار debounce در `DriverForwardingStrategyTest.kt`؛ افزایش `BARPRO_VERSION_CODE=21` و `BARPRO_VERSION_NAME=2.5.2` در `gradle.properties`.

## APKهای امضاشدهٔ ۲٫۵٫۲ (انتشار عمومی GitHub)

هر دو فایل با همان امضاکنندهٔ ناوگان (`e8a9dec1977df7b260a99979d3c58867d01a00f5dfc587034e33513d868549f5`) و Scheme v2 امضا شده‌اند؛ `minSdk=24`، `targetSdk=36`، غیرقابل‌دیباگ (non-debuggable) و فاقد `assets/barpro_hub_install.json` هستند. مراحل نصب در [INSTALL_2_5_2.fa.md](INSTALL_2_5_2.fa.md) و همان نسخه در دارایی انتشار (`INSTALL.fa.md`) آمده است.

| نقش | فایل (دارایی GitHub Release `v2.5.2`) | پکیج / نسخه | حجم (بایت) | SHA-256 |
| --- | --- | --- | --- | --- |
| Driver | `Forward-BarPro-Driver-2.5.2.apk` | `ir.barpro.fleet.smsforwarder.driver` · `2.5.2-driver` (`21`) | 4,437,210 | `912bf0678b0a51ef4145f495f1abd0bf0fec179ca5a097787a2be6bb084c756e` |
| Hub (ارتقای هاب فعلی) | `Forward-BarPro-Hub-2.5.2.apk` | `ir.barpro.fleet.smsforwarder.hub` · `2.5.2-hub` (`21`) | 4,469,962 | `6eaa747c7704cf0ab850ed9dad386541b2991d28ca9bf34e3096b65702fbbd0d` |

لینک‌های دانلود مستقیم:

- Driver: https://github.com/amir-hdri/SMS-Forwarder-Pro/releases/download/v2.5.2/Forward-BarPro-Driver-2.5.2.apk
- Hub: https://github.com/amir-hdri/SMS-Forwarder-Pro/releases/download/v2.5.2/Forward-BarPro-Hub-2.5.2.apk
- بررسی یکپارچگی: https://github.com/amir-hdri/SMS-Forwarder-Pro/releases/download/v2.5.2/SHA256SUMS

## راستی‌آزمایی و شواهد (۲۰۲۶-۱۲-۲۵)

- **آزمون‌های JVM (این درخت):**
  - `./gradlew --offline testDriverDebugUnitTest testHubDebugUnitTest` → **Driver**: ۴۵۴ مورد (۴۵۲ پاس، ۲ skip)، **Hub**: ۳۸۶ مورد (۳۷۵ پاس، ۱۱ skip)؛ جمع **۸۴۰ مورد، ۸۲۷ پاس، ۱۳ skip اختیاری، ۰ شکست/خطا**.
  - شامل ۶ تست جدید در `DriverHeartbeatAndProbeReliabilityTest` (debounce خطاهای سریع، ادامهٔ هشدار برای خطاهای ≥۳۰ ثانیه، عدم restart/heartbeat تکراری با `restartIfActive=false`، پیام متمایز HTTP 502، مهلت poll تست پیامک، ادامهٔ poll در خطای شبکه گذرا و 502).
- **Lint دیباگ:** `./gradlew --offline lintDriverDebug lintHubDebug` → `driverDebug`: **۰ خطا / ۹۸ هشدار**، `hubDebug`: **۰ خطا / ۹۹ هشدار** (BUILD SUCCESSFUL).
- **راستی‌آزمایی APKها:** `apksigner verify --print-certs` امضای Scheme v2 با گواهی `e8a9dec1977df7b260a99979d3c58867d01a00f5dfc587034e33513d868549f5` و `aapt2 dump badging` نسخه‌های `21` (`2.5.2-driver` / `2.5.2-hub`)، `minSdk=24` و `targetSdk=36` را تأیید کردند؛ هر دو non-debuggable و بدون `assets/barpro_hub_install.json` هستند.
- **بررسی DEX (هر دو APK):** وجود `http://87.107.160.251/api/v1/otp/sms-forwarder`، شماره‌های هاب `09966567754` و `09047119812`، `X-BarPro-Bootstrap-Reason`، `sim_origin_mismatch` و `OverwritingInputMerger`؛ نبود `https://87.107.160.251`.
- **ورودی‌های ساخت:** `releases/v2.5.2/SOURCE_INPUTS.json` شامل **۲۱۶** فایل سورس/ساخت کامیت `89f8cb2` (بدون تغییر پس از build) و `releases/v2.5.2/VERIFICATION.json` با خلاصهٔ شواهد است. `SHA256SUMS` همهٔ ۵ دارایی این پوشه را پوشش می‌دهد.

## وضعیت سرورها و مسیر توزیع

- همهٔ ۹ میزبان BarPro (`barpro-central`، `barpro-worker-1..3`، `barpro-worker-5..9`) در ۲۰۲۶-۱۲-۲۵ بررسی شدند: کانتینرهای backend/celery/plus-worker سالم و روی بک‌اند `01bae120747244c81ad61516693a51a3a9bad6c9` (برابر `origin/main` مخزن `BarPro-main`) و nginx/squid روی `c0f5578fb1f3ad3c0205732359eabb5f2e8da4ca` بودند.
- `GET http://87.107.160.251/api/v1/otp/health` پاسخ `200` با `{"status":"healthy","redis_connected":true,"token_configured":true,"intake_ready":true,"protocol":"barpro-otp-v1"}` داد و لاگ‌های backend ارسال موفق `200` از مسیر `/api/v1/otp/sms-forwarder/...` و نبود خطای 5xx روی این مسیر را نشان دادند.
- در بازهٔ `6004a6b6..01bae120` مخزن `BarPro-main` هیچ تغییری در `otp_forwarder.py`، `otp_delivery.py`، `forwarder_health.py` و `forwarder_bootstrap.py` نبود؛ بنابراین سمت سرور برای پروتکل فورواردر نیازی به تغییر/دیپلوی جدید نداشت.
- روی سرورها میزبان APK فورواردر بارپرو وجود ندارد (`/opt/barpro-mobile-access` متعلق به اپ جداگانهٔ `ir.barpro.mobileaccess.driver` نسخهٔ 2.2.2 است و دست‌نخورده ماند). توزیع Forward BarPro در سری 2.5.x از طریق دانلود مستقیم APK از GitHub Release انجام می‌شود و URLهای کانال آپدیت/config در `gradle.properties` عمداً خالی‌اند.

## مرزها و محدودیت‌ها

- این نسخه از نظر کد، آزمون JVM، Lint دیباگ، بیلد/امضا و راستی‌آزمایی هش تأیید شده است؛ نصب روی گوشی واقعی راننده/هاب، دریافت SMS واقعی از اپراتور، ثبت راننده در پنل BarPro و صدور بارنامه در UTCMS همچنان نیازمند آزمون میدانی هستند.
- سندهای امضاشدهٔ کانال (`barpro-*.config.signed` / `barpro-*.update.signed`) برای ۲٫۵٫۲ مجدداً امضا نشدند چون URLهای کانال در این تحویل خالی‌اند و کلید خصوصی ECDSA در این محیط در دسترس نیست؛ APKها همان assetهای آفلاین قبلی را دارند و remote config/self-update غیرفعال می‌ماند.
