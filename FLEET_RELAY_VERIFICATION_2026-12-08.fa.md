> **سند تاریخی (snapshot 2026-12-08):** این گزارش رفتار TLS/GSM-only همان تاریخ را ثبت می‌کند؛ در 2.5 سنترال به HTTP پورت ۸۰ منتقل شد و 2.5.1 اصلاحات فاز ۱ فعال‌سازی (`Retry-After`، علت 403، چرخش سیم، MCC/MNC، امضای هاب، debounce) اضافه شد. جزئیات فعلی در [RELEASE_2_5_1.fa.md](RELEASE_2_5_1.fa.md) و [ACTIVATION_ENROLLMENT.md](ACTIVATION_ENROLLMENT.md) آمده است.


# اصلاح و راستی‌آزمایی مسیر OTP ناوگان — ۲۰۲۶-۱۲-۰۸

این سند مسیر آزموده‌شدهٔ آن تاریخ را ثبت می‌کند. تغییر سنترال به HTTP مستقیم و بیلدهای زیروکانفیگ ۲٫۵ در [گزارش نسخهٔ ۲٫۵](RELEASE_2_5.fa.md) آمده‌اند.

دامنهٔ این گزارش، سورس راننده/هاب در `SMS-Forwarder-Pro` و دریافت‌کنندهٔ اصلی در `BarPro-main` است. شناسهٔ مبنا برای اندروید `8875fd2` و برای BarPro `46a14549` است؛ آزمون‌ها با تغییرات محلی این کار اجرا شده‌اند. بک‌اند نمونهٔ `backend/` جایگزین دریافت‌کنندهٔ اصلی نیست.

## قرارداد اصلاح‌شده

| نتیجهٔ عملی | کنترل قابل تکرار |
| --- | --- |
| کد ۵ رقمی از متن دارای نشانهٔ OTP استخراج می‌شود؛ شمارهٔ بارنامه و اعداد نامعتبر همچنان رد می‌شوند. قالب‌های معتبر ۶ رقمی قبلی حفظ شده‌اند. HTTP و BP1 برای یک پیامک همان کد انتخاب‌شده و همان زمان را می‌فرستند، حتی وقتی متن عدد دیگری هم دارد. | `DriverForwardingStrategyTest.contextualFiveDigitOtpReachesHttp` و `httpAndGsmUseTheSameSelectedCodeAndSourceTime` |
| راننده ابتدا از اینترنت می‌فرستد. رد قطعی HTTP یا محدودیت نرخ (`429`) حتی با بدنهٔ بی‌پاسخ باعث SMS نمی‌شود. محدودیت نرخ به صف برمی‌گردد و توقف ثبت‌شده تا لحظهٔ تحویل به مودم کنترل می‌شود. در اتصال بدون پاسخ نیز بخشی از مهلت به پشتیبان اختصاص دارد. | `DriverForwardingStrategyTest.slowErrorBodyCannotTurnRejectionOrRateLimitIntoPaidFallback`، `rateLimitLeavesTheOutboxForTheScheduledRetry`، `stopSavedWhileRoomStillEnabledPreventsPaidFallback` و `silentHttpLeavesTimeForBoundedGsmFallback` |
| درخواست OTP، سلامت و رسید به سنترال روی TLS است. پروفایل قدیمی HTTP برای ترافیک OTP به درگاه TLS نگاشت می‌شود؛ سیاست لینک/فعال‌سازی قدیمی جداست. مسیر عمومی ثبت‌نشدهٔ راننده با اعتبار محدود به شماره، در صورت داشتن شمارهٔ معتبر، به مسیر همان شماره تبدیل می‌شود. | `DriverForwardingStrategyTest.testHttpForwardingAttachesWebhookTokenHeaderAndSucceeds`، `NativeRelaySafetyTest.nativeDriverPostsAContextualFiveDigitOtpWithItsCarrierTimestamp` و کنترل گواهی با CA خود اپ (`TLS verify 0`؛ HEAD مسیر POST-only برابر `405`) |
| هاب و سرور فرستندهٔ غیرشماره‌ای یا نامنطبق را رد می‌کنند. زمان درج‌شده در پاکت ملاک انقضا و هویت آن است؛ زمان ورود به هاب جای آن نمی‌نشیند. | `PrivateHubRelayTest.scopedHubRelaysDriverHmacThroughEncryptedOutboxToAuthoritativeTlsGateway` و `test_gateway_origin_must_be_a_phone_address` |
| پنجرهٔ اعتبار ۳۰۰ ثانیه و تلورانس ساعت آینده ۳۰ ثانیه است. BarPro زمان مبدأ را جداگانه حفظ می‌کند و در رسید برمی‌گرداند؛ جلو بودن ساعت گوشی، عمر OTP یا پنجرهٔ تطبیق آن را بیشتر نمی‌کند. اعلان برنامهٔ پیامک شاهد زمان یا فرستندهٔ اپراتور نیست. | `ProductionFixesVerificationTest` و `test_tolerated_clock_skew_keeps_source_timestamp_without_extending_lifetime` |
| تطابق شماره، متن و زمان دقیق، پیام عادی تکراری را تشخیص می‌دهد. پاکت امضاشده با همان هویت و زمان داخلی تشخیص داده می‌شود، حتی اگر رکورد هابِ نسخهٔ ۱۰ زمان ورود را ذخیره کرده باشد. مهاجرت Room از ۱۰ به ۱۱ رکوردهای قبلی را نگه می‌دارد و تأیید اپراتوری قبلی را از موفقیت سرور متمایز می‌کند. | `DriverForwardingStrategyTest.sameTextAtTwoCarrierTimesCreatesTwoEvents`، `PrivateHubRelayTest.anArrivalStampedLegacyRelayStillDeduplicatesTheExactPacket` و `DatabaseMigrationTest` |
| «ارسال اپراتوری»، «تحویل به هاب» و «ثبت در سرور» سه وضعیت متمایزند. استعلام خواندنی تنها رسید پذیرفته‌شدهٔ همان راننده و نسل فعلی اعتبار را تأیید می‌کند. با رسید معوق، ارسال اینترنتی می‌تواند همان رویداد را بازیابی کند؛ این مسیر پیامک پولی دیگری نمی‌فرستد. | `SmsDispatchReliabilityTest.modemAcknowledgementRequiresAnExactServerReceiptBeforeSuccess`، `pendingCarrierReceiptCanRecoverOverHttpWithoutPayingForAnotherSms` و `test_prior_epoch_event_is_not_acknowledged_by_current_credentials` |
| صف هاب صفحه‌بندی می‌شود و در هر دسته حداکثر هشت ارسال هم‌زمان دارد. انقضای یک ردیف هنگام ارسال، ردیف‌های تازهٔ بعدی را متوقف نمی‌کند. | `PrivateHubRelayTest.recoversThousandQueuedDriversWithoutTruncatingOrMixingEvents` و `anExpiringRowCannotAbortRecoveryForFreshRows` |

پیش از اصلاحات بازبینی، ۸ مورد رگرسیون اندروید و ۳ مورد رگرسیون BarPro شکست قابل تکرار داشتند. همان موارد در اجرای نهایی موفق شدند. آزمون‌ها از پیام‌ها، ساعت‌ها و پاسخ‌های ساختگی استفاده کردند.

## ظرفیت سرور

آزمون `BarPro-main/tests/test_otp_delivery_contract.py::test_fleet_of_1000_drivers_has_one_independent_receipt_per_otp` مسیرهای HTTP برنامه را با ASGI در همان فرایند و با Redis محلیِ مجزا اجرا کرد. درخواست‌ها از اعتبارهای ساختگی محدود به شماره و امضای دستگاهِ هاب آزمایشی استفاده کردند. هر ۱٬۰۰۰ هویت از یک کد و زمان یکسان استفاده کردند تا اختلاط بین شماره‌ها قابل تشخیص باشد. در هر گروه، ارسال مستقیم و رلهٔ هاب هم‌پوشانی داشتند؛ تا ۳۲ گروه هم‌زمان فعال بودند.

- **۲٬۰۰۰ ارسال احراز‌شده، ۱٬۰۰۰ رویداد پذیرفته‌شده، ۱٬۰۰۰ پاسخ تکراری و ۱٬۰۰۰ رسید دقیق و جدا.** همهٔ شماره‌ها، هویت‌های رویداد و زمان‌های اصلی با انتظار تطبیق داشتند.
- در اجرای اختصاصی پس از بازبینی، ارسال‌ها، استعلام‌ها و تطبیق رویدادهای Redis **۱۳٫۷۰۰ ثانیه** طول کشید. فراخوانی تجاری فعال‌سازی و بیدارکردن پردازشگر در این آزمون جایگزین شدند تا پذیرش و صف OTP مستقل سنجیده شود.
- بستهٔ اصلی دریافت، کنترل‌های دفاعی و چرخهٔ پردازش BarPro بعد از اصلاحات بازبینی: **۱۸۴ آزمون موفق**. بستهٔ جداگانهٔ تجزیهٔ کد و وب‌هوک **۱۴ آزمون موفق** داشت. Ruff برای سه فایل مرتبط با OTP موفق بود.

```sh
# از ریشهٔ BarPro-main
PYTHONDONTWRITEBYTECODE=1 SENTRY_DSN= .venv/bin/pytest -q -p no:cacheprovider \
  tests/test_otp_delivery_contract.py tests/test_otp_forwarder_hardening.py tests/test_otp_wakeup_and_lifecycle.py
PYTHONDONTWRITEBYTECODE=1 SENTRY_DSN= .venv/bin/pytest -q -p no:cacheprovider tests/test_otp_forwarder.py
PYTHONDONTWRITEBYTECODE=1 SENTRY_DSN= .venv/bin/pytest -q -s -p no:cacheprovider \
  tests/test_otp_delivery_contract.py -k fleet_of_1000
```

## آزمون‌های اندروید و بازیابی صف هاب

اجرای نهایی آزمون‌های JVM و Lint در **۳ دقیقه و ۴۲ ثانیه** موفق شد. آمار هر نقش از گزارش XML استخراج شد:

| نسخهٔ آزمایشی | کل موارد | موفق | اجرا نشده (`skip`) | شکست یا خطا | Lint |
| --- | ---: | ---: | ---: | ---: | --- |
| Driver Debug | ۴۲۱ | ۴۱۹ | ۲ | ۰ | ۰ خطا، ۸۷ هشدار |
| Hub Debug | ۳۵۲ | ۳۴۵ | ۷ | ۰ | ۰ خطا، ۸۷ هشدار |
| جمع دو نقش | ۷۷۳ | ۷۶۴ | ۹ | ۰ | |

- هاب ۱٬۰۰۰ ردیف رمز‌شده از ۱٬۰۰۰ رانندهٔ ساختگی را در آزمون JVM از صف Room خواند و با درگاه شبیه‌سازی‌شده تطبیق داد. بازیابی به‌همراه بازخوانی دوم (**صفر** ردیف باقی‌مانده) **۱٬۱۵۶ میلی‌ثانیه** طول کشید. همهٔ شماره‌ها و زمان اصلی کنترل شدند.
- آزمون راننده با اتصال TCP بی‌پاسخ، فرصت ارسال پشتیبان را تأیید کرد. آزمون رد قطعی HTTP، جداسازی تأیید اپراتوری از رسید سرور و مهاجرت با دادهٔ قبلی هم موفق بودند.

```sh
./gradlew --offline :app:testDriverDebugUnitTest :app:testHubDebugUnitTest \
  :app:lintDriverDebug :app:lintHubDebug --continue --console=plain
```

گزارش‌های محلی: `app/build/test-results/testDriverDebugUnitTest/`، `app/build/test-results/testHubDebugUnitTest/` و `app/build/reports/lint-results-{driver,hub}Debug.html`. زمان بازیابی در `testHubDebugUnitTest/TEST-com.example.PrivateHubRelayTest.xml` با برچسب `HUB OUTBOX` ثبت شده است.

## گوشی متصل

روی سامسونگ `SM-S711B` با Android 16، بیلدهای نهایی Debug راننده و هاب (`2.1.15-driver` و `2.1.15-hub`، کد `18`) و APKهای آزمون با نصب درجا (`adb install -r`) نصب شدند. کلاس `com.example.NativeRelaySafetyTest` در هر نقش چهار آزمون موفق داشت: **۸ موفق، صفر شکست، ۲ آزمون مختص نقش مقابل**. پس از آزمون، فعالیت اصلی هر دو اپ با نتیجهٔ `Status: ok` باز شد.

- در راننده، OTP نمونهٔ ۵ رقمی به‌صورت `کد ورود: 12345` با همان مهر زمان، فرستنده و مسیر شماره‌دار به درگاه TCP محلی رسید.
- در هاب، همان متن پاکت امضاشده و فرستندهٔ معتبر از مسیر `/sms-gateway` به درگاه محلی رسیدند.
- ذخیرهٔ امن، تفسیر PDU و عدم اشتباه‌گرفتن وضعیت موقت/شکست با رسید تحویل، روی خود Android بررسی شدند. گزارش خام هر نقش چهار `INSTRUMENTATION_STATUS_CODE: 0`، یک مورد `-4` برای نقش مقابل، و `INSTRUMENTATION_CODE: -1` داشت.
- در اجرای اول، اتصال آزمون از مسیری گذشت که اپ برای شبکهٔ غیرمحلی انتخاب می‌کند و به سرور محلی نرسید. فرایند آزمون در بستن سوکت هم خطا داد. در اجرای نهایی، سرور آزمون فقط روی `127.0.0.1` گوش داد، مسیر محلی در خود آزمون جدا شد و مدیریت بسته‌شدن سوکت اصلاح شد. بیلدهای اپ و تنظیمات شبکهٔ گوشی برای این اصلاح تغییر نکردند.

فایل نصب‌شدهٔ هر چهار بسته از روی دستگاه با `pm path` پیدا شد. SHA-256 همان فایل روی گوشی با SHA-256 خروجی بیلد برابر بود:

| APK نصب‌شده | SHA-256 تأییدشده روی گوشی |
| --- | --- |
| `app/build/outputs/apk/driver/debug/app-driver-debug.apk` | `adb7591467333e4704e85c4aa8b33cdee6675aa979b9da9e0a43f8d0b72a397f` |
| `app/build/outputs/apk/hub/debug/app-hub-debug.apk` | `7e3c2e8347e994e8a4dd9d5a24df28651e6e76722dc39f2cebeb0d59f914bea2` |
| `app/build/outputs/apk/androidTest/driver/debug/app-driver-debug-androidTest.apk` | `61ec30b706b0818d7757e2e7cfbe6858b324a00b7011222ae032b645b12a1bda` |
| `app/build/outputs/apk/androidTest/hub/debug/app-hub-debug-androidTest.apk` | `2d9990c68e648bae25cd9ce87b6181f6cc3405494d2f51917610db862ce1d41c` |

```sh
./gradlew --offline :app:assembleDriverDebug :app:assembleHubDebug \
  :app:assembleDriverDebugAndroidTest :app:assembleHubDebugAndroidTest
# PHONE_SERIAL: شناسهٔ دستگاه آزمون را از adb devices انتخاب کنید.
for role in driver hub; do
  adb -s "$PHONE_SERIAL" install -r "app/build/outputs/apk/$role/debug/app-$role-debug.apk"
  adb -s "$PHONE_SERIAL" install -r "app/build/outputs/apk/androidTest/$role/debug/app-$role-debug-androidTest.apk"
done
adb -s "$PHONE_SERIAL" shell am instrument -w -r \
  -e class com.example.NativeRelaySafetyTest ir.barpro.fleet.smsforwarder.driver.test/androidx.test.runner.AndroidJUnitRunner
adb -s "$PHONE_SERIAL" shell am instrument -w -r \
  -e class com.example.NativeRelaySafetyTest ir.barpro.fleet.smsforwarder.hub.test/androidx.test.runner.AndroidJUnitRunner
```

## راستی‌آزمایی اتصال زنده به سنترال — ۲۰۲۶-۱۲-۰۸، ساعت ۲۰:۱۷ تا ۲۰:۱۹ UTC

دسترسی HTTP و HTTPS روی IP `87.107.160.251` از بیرون، و وضعیت کانتینر API از طریق SSH با کلید میزبان ثبت‌شده بررسی شدند:

| کنترل زنده | مشاهده |
| --- | --- |
| HTTP روی پورت ۸۰ برای `/api/v1/otp/sms-forwarder` و `/api/v1/otp/sms-gateway` | برای هر مسیر: `HEAD` برابر `405` و `POST {}` بدون اعتبار برابر `401`؛ هیچ تغییرمسیر ثبت نشد. |
| HTTPS روی همان IP و همان دو مسیر | برای هر مسیر: `HEAD` برابر `405`، `POST {}` بدون اعتبار برابر `401`، و بررسی گواهی با CA تعبیه‌شده در اپ موفق (`TLS_verify=0`). این اتصال با IP انجام شد و به دامنه یا CA عمومی نیاز نداشت. |
| `GET /healthz` و `GET /readyz` از داخل کانتینر API | هر دو `200`؛ وضعیت `barpro-backend` برابر `running / healthy`. |
| کد داخل کانتینر فعال | revision ثبت‌شده `f6cbdc30c3010624ec6f9935990c6560dfdf8138` است. شاخهٔ رویداد `OTP_RECEIPT_STATUS` و تابع `lookup_otp_receipt` در فایل‌های فعال وجود ندارند. |

| فایل دریافت OTP | پیشوند SHA‑256 سنترال | پیشوند SHA‑256 تغییرات محلی آزموده‌شده |
| --- | --- | --- |
| `app/api/routes/otp_forwarder.py` | `350ad4ee8ad3` | `fd332a999699` |
| `app/services/otp_delivery.py` | `e6299a0564e8` | `cc10a647ca06` |

درگاه عملیاتی پاسخ می‌دهد، اما هنوز نسخهٔ دریافت‌کنندهٔ رسید جدید را اجرا نمی‌کند. پاسخ `401` واقعاً از سنترال دریافت شد. اثر `401`، `429`، توقف و اتصال معطل بر تصمیم ارسال پیامک در آزمون‌های کنترل‌شدهٔ اندروید سنجیده شد؛ این بررسی زنده شامل ارسال OTP یا ایجاد محدودیت نرخ نبود.

## بازآزمایی روی گوشی متصل — ۲۰۲۶-۱۲-۰۸، ساعت ۲۰:۲۶ تا ۲۰:۳۰ UTC

روی سامسونگ `SM-S711B` با Android 16، بسته‌های آزمون موجود بودند و خود اپ‌های راننده و هاب در فهرست بسته‌ها نبودند. همان دو APK آزمایشی دوباره نصب شدند. SHA‑256 هر چهار بستهٔ نصب‌شده با جدول بالا تطابق داشت.

| کنترل تازه | نتیجه |
| --- | --- |
| `NativeRelaySafetyTest` روی Driver و Hub | هر نقش ۴ آزمون موفق و ۱ مورد مختص نقش مقابل؛ مجموع **۸ موفق، صفر شکست**. |
| اجرای عادی اپ‌ها | هر دو `MainActivity` با `Status: ok` باز شدند. پس از شروع بازآزمایی، رخداد کرش تازه‌ای برای اپ‌ها ثبت نشد. |
| دریافت و ارسال خودکارِ ورودی ساختگی | راننده کد پنج‌رقمی و زمان اصلی را به سرور TCP روی خود گوشی فرستاد؛ هاب پاکت امضاشده را با محتوای اصلی رله کرد. آزمون به ورود یا تأیید کد از صفحهٔ راننده نیاز نداشت. |
| شبکهٔ واقعی گوشی به سنترال | مسیر پیش‌فرض Wi‑Fi معتبر و غیرVPN بود. اتصال TCP به `87.107.160.251:80` و `:443` موفق شد. درخواست‌های خالی `POST` به مسیرهای راننده و هاب روی هر دو پروتکل تا حدود ۶٫۵ ثانیه پاسخ دریافت نکردند. |
| تفکیک مرحلهٔ توقف | `HEAD` از گوشی روی HTTP در خواندن پاسخ معطل شد؛ روی HTTPS در مرحلهٔ برقراری اتصال امن، پیش از دریافت پاسخ، معطل شد. آزمون مقایسه‌ای همان `HEAD` از مک روی هر دو مسیر حمل‌ونقل `405` گرفت. |
| تطبیق با گزارش ورودی Nginx | هر دو درخواست نشانه‌گذاری‌شدهٔ مک ثبت شدند؛ برای هیچ‌یک از دو درخواست نشانه‌گذاری‌شدهٔ گوشی رکوردی پیدا نشد. این مشاهده علت دقیق توقف در مسیر شبکه را تعیین نمی‌کند. |

مجوزهای موقت آزمون به حالت پیش از اجرا برگشتند؛ مجوزهای SMS هر دو نصب آزمایشی پس از آزمون اعطا نشده بودند. در این اجرا پروفایل واقعی فعال نشد. بیلدهای نصب‌شده همچنان OTP سنترال را روی HTTPS می‌فرستند. دریافت پاسخ زندهٔ BarPro از این گوشی در شبکهٔ آزموده‌شده تأیید نشد.

## حدود پذیرش

سنجش ۱٬۰۰۰ راننده و آزمون‌های سامسونگ با ورودی‌های ساختگی انجام شدند. ارسال واقعی روی شبکهٔ اپراتور، صدور واقعی بارنامه و ظرفیت محیط عملیاتی سنجیده نشدند. استعلام رسید از سرور عملیاتی به استقرار نسخهٔ جدید دریافت‌کنندهٔ `BarPro-main` نیاز دارد. این تغییرات و APKهای آزمایشی در محیط توسعه‌اند.
