> **سند تاریخی (تحویل محلی 2.5.1):** این تحویل با انتشار عمومی 2.5.2 جایگزین شده است؛ برای نسخهٔ جاری [RELEASE_2_5_2.fa.md](RELEASE_2_5_2.fa.md) و [INSTALL_2_5_2.fa.md](INSTALL_2_5_2.fa.md) را ببینید.

# فورواردر بارپرو ۲٫۵٫۱ — اصلاحات فاز ۱ فعال‌سازی (2026-12-18)

نسخهٔ **2.5.1** (`versionCode=20`) بر پایهٔ کامیت `5569b2b` (هم‌تراز با بک‌اند دیپلوشدهٔ `6004a6b6` روی هر ۹ میزبان BarPro) به‌صورت دو APK محلی ساخته و امضا شده است. آخرین Release/Tag عمومی روی GitHub همچنان `v2.1.15` (کد 18) است.

## تغییرات کلیدی فاز ۱

- **`Retry-After` واقعی (`BootstrapClient` / `BootstrapCoordinator`):** خواندن هدر `Retry-After` سرور در پاسخ‌های `429` challenge و poll و انتظار با همان مقدار (سقف ۹۰۰ ثانیه).
- **علت دقیق `403`:** خواندن `X-BarPro-Bootstrap-Reason` و `X-BarPro-Bootstrap-Denied-At` و نمایش پیام فارسی دقیق برای هر ۵ علت شناخته‌شده + ساعت رد سرور (`HH:mm`).
- **چرخش فوری سیم‌کارت و رفع Lockstep:** روی `sim_origin_mismatch` با حداقل فاصلهٔ ۲۰ ثانیه به سیم بعدی می‌چرخد و مقصد هاب را از چرخش سیم جدا می‌کند (پوشش کامل زوج‌های سیم × مقصد).
- **ترجیح MCC/MNC (`CarrierDetector` / `BootstrapSms`):** در صورت خوانا نبودن شمارهٔ سیم، گروه اپراتوری MCC/MNC با شمارهٔ راننده تطبیق داده می‌شود.
- **ساعت کالیبرهٔ هاب (`HubRequestAuth`):** امضای درخواست‌های هاب با `ServerClock.calibratedNow(context)` در هر سه مسیر سازنده.
- **مهار prove تکراری (`SmsReceiver` / `HubBootstrapWorker`):** `BootstrapProofDebounce` پیش از `goAsync` و `initialDelay=5s` روی work یکتای `KEEP` برای ادغام redeliveryهای پیامک.
- **Heartbeat (`SmsForwardRepository` / `DriverActivationRuntime`):** `DriverHeartbeatGate` فقط موفقیت را ثبت می‌کند (شکست تلاش بعدی را سرکوب نمی‌کند) و پس از فعال‌سازی تا ۳ تلاش فوری انجام می‌شود (`CancellationException` propagate می‌شود).
- **نرمال‌سازی نام (`EnrollmentContract`):** هم‌تراز با `_driver_identity_signature` سرور (`ي/ى→ی`، `ك→ک`، `آ/أ/إ/ٱ→ا`، `ة→ه`، نیم‌فاصله، حذف اعراب، جمع فاصله‌ها).

## APKهای امضاشدهٔ محلی (قابل نصب به‌صورت Update روی ۲٫۵)

مراحل نصب در [INSTALL_2_5_1.fa.md](INSTALL_2_5_1.fa.md) آمده است.

پوشه: `app/build/outputs/distribution/Forward-BarPro-2.5.1/` (ساخته‌شده با `-PBARPRO_VERSION_CODE=20 -PBARPRO_VERSION_NAME=2.5.1` از `5569b2b`؛ فایل `gradle.properties` نیز به `2.5.1` / `20` به‌روز شد).

| نقش | فایل | پکیج / نسخه | SHA-256 |
| --- | --- | --- | --- |
| Driver | `Forward-BarPro-Driver-2.5.1.apk` | `ir.barpro.fleet.smsforwarder.driver` · `2.5.1-driver` (`20`) | `fed86341e2493547ebca4246a502823351a7695e1b7d5e311295d1327cc3c8cb` |
| Hub (ارتقای هاب فعلی) | `Forward-BarPro-Hub-2.5.1.apk` | `ir.barpro.fleet.smsforwarder.hub` · `2.5.1-hub` (`20`) | `295d9f30edcb7a8c76d9eb2390c49a487222274929f8efb65e795c55a65ddc75` |

### راستی‌آزمایی بیلد و قرارداد
- `apksigner`: هر دو APK با Scheme v2 و گواهی ناوگان (`e8a9dec1977df7b260a99979d3c58867d01a00f5dfc587034e33513d868549f5`) تأیید شدند؛ غیرقابل‌دیباگ و فاقد `assets/barpro_hub_install.json`.
- بررسی DEX در هر دو فایل: وجود `http://87.107.160.251/api/v1/otp/sms-forwarder`، شماره‌های هاب `09966567754` و `09047119812`، `X-BarPro-Bootstrap-Reason` و `sim_origin_mismatch`؛ نبود `https://87.107.160.251`.
- تست‌ها (بر اساس بازبینی سورس `5569b2b` در `BarPro-main/docs/audits/2026-12-18/phase1-forwarder-release/SOURCE_REVIEW.fa.md`): مجموعهٔ کامل Driver ۴۴۸ تست (۲ skip) و Hub ۳۸۰ تست (۷ skip) سبز، lint هر دو variant سبز؛ اجرای اجباری `--rerun-tasks` روی کلاس‌های فاز ۱: Driver ۷۰ تست و Hub ۳۰ تست با ۰ شکست.

## راستی‌آزمایی مستقل مستندات و ساخت — ۲۰۲۶-۱۲-۱۹

- **آزمون‌های JVM (اجرای تازه این درخت):** Driver ۴۴۸ مورد (۴۴۶ پاس، ۲ skip) و Hub ۳۸۰ مورد (۳۷۳ پاس، ۷ skip)؛ جمع ۸۲۸ مورد، ۸۱۹ پاس، ۹ skip، ۰ شکست/خطا (`./gradlew --offline testDriverDebugUnitTest testHubDebugUnitTest`).
- **Lint:** `lintDriverDebug` و `lintHubDebug` هر دو موفق با `0 errors` (۹۸ و ۹۹ هشدار).
- **APK:** `apksigner` Scheme v2 با همان امضاکننده، `aapt2 dump badging` با `versionCode=20`، نام‌های `2.5.1-driver`/`2.5.1-hub`، `minSdk=24` و `targetSdk=36` را تأیید کرد؛ SHA-256 هر دو فایل با جدول بالا برابر است و DEX شامل آدرس HTTP مرکزی، شماره‌های هاب، `X-BarPro-Bootstrap-Reason` و `sim_origin_mismatch` و فاقد `https://87.107.160.251` است.
- **GitHub:** در ۲۰۲۶-۱۲-۱۹، `gh release list` همچنان `v2.1.15` (کد ۱۸) را به‌عنوان Latest نشان داد و تنها tag محلی/راه دور `v2.1.15` است؛ 2.5.1 روی GitHub منتشر نشده است.
- **مستندات:** `README.md`، `ARCHITECTURE.md`، `API_DOCUMENTATION.md`، `USER_GUIDE.md`، `PRIVACY_POLICY.md`، `PROJECT_STRUCTURE.md`، `ACTIVATION_ENROLLMENT.md`، `AGENTS.md` و همین گزارش با سورس `5569b2b` تطبیق داده و اصلاح شدند؛ سندهای تاریخ‌دار به‌عنوان snapshot برچسب خوردند.

## مرز باقی‌مانده

این نسخه از نظر کد، بیلد و امضا تأیید شده است؛ اما هنوز روی گوشی واقعی نصب نشده و شاهد میدانی زندهٔ `challenge → SMS → prove → grant → heartbeat` (پس از ثبت راننده در پنل BarPro) اخذ نشده است.
