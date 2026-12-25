# Forward BarPro
# سامانه هوشمند فورواردر پیامک بارپرو (Forward BarPro)

## نسخهٔ در حال آماده‌سازی روی `main`: 2.5.3، کد 22 — 2026-12-26

در نسخهٔ **2.5.3** (`versionCode=22`)، فال‌بک پیامکی سلامت راننده (`HEALTH_CHECK` از مسیر راننده ← هاب ← سرور) برای حالت قطعی اینترنت موبایل (`httpStatusCode == null`) بازگردانده شد و با محدودیت **حداکثر یک پیامک در هر ۲۴ ساعت** (`DRIVER_SMS_LIVENESS_MIN_INTERVAL_MS = 24h`) همراه با پنجرهٔ اعتبار ۲۴ ساعتهٔ حضور پیامکی در سرور بارپرو (`FORWARDER_SMS_HEARTBEAT_STALE_SECONDS=86400`) هم‌راستا شد. روی پاسخ HTTP (موفق یا خطای 4xx/5xx سرور) هیچ پیامکی مصرف نمی‌شود. جزئیات در [CHANGELOG.md](CHANGELOG.md).

## نسخهٔ جاری (انتشار عمومی GitHub): 2.5.2، کد 21 — 2026-12-25

نسخهٔ **2.5.2** (`versionCode=21`) از کامیت `89f8cb2` به‌صورت عمومی روی GitHub با تگ/انتشار [v2.5.2](https://github.com/amir-hdri/SMS-Forwarder-Pro/releases/tag/v2.5.2) منتشر شده و جایگزین `v2.1.15` (کد 18) به‌عنوان Latest است. این نسخه ریشه‌ای هشدارهای تکراری قطع اتصال و Heartbeat تکراری را برطرف می‌کند: شمارش خطاهای سریع پشت‌سرهم (زیر ۳۰ ثانیه) به‌عنوان یک رخداد قطعی (`ServerHealthMonitor`)، جلوگیری از restart حلقهٔ پایش و heartbeat تکراری با `restartIfActive=false` در `SmsForwarderService`، پیام‌های متمایز HTTP `502`/`504`، و افزایش مهلت Polling تست پیامک راننده به ۲۵ بار هر ۳ ثانیه (سقف ۷۵ ثانیه با ادامه در خطای شبکه/`5xx` گذرا). اصلاحات فاز ۱ فعال‌سازی 2.5.1 نیز حفظ شده‌اند. جزئیات و هش APKها در [RELEASE_2_5_2.fa.md](RELEASE_2_5_2.fa.md) و مراحل نصب در [INSTALL_2_5_2.fa.md](INSTALL_2_5_2.fa.md) آمده است. تحویل‌های 2.5 و 2.5.1 به‌عنوان snapshotهای محلی تاریخی نگه داشته شده‌اند.

راستی‌آزمایی در ۲۰۲۶-۱۲-۲۵ روی همین درخت و با JDK 21 انجام شد:

- **آزمون‌های JVM:** Driver ۴۵۴ مورد (۴۵۲ پاس، ۲ skip) و Hub ۳۸۶ مورد (۳۷۵ پاس، ۱۱ skip)؛ جمع **۸۴۰ مورد، ۸۲۷ پاس، ۱۳ skip اختیاری، ۰ شکست/خطا** (`./gradlew --offline testDriverDebugUnitTest testHubDebugUnitTest`).
- **APKهای منتشرشده:** هر دو با `versionCode=21`، نام‌های `2.5.2-driver` / `2.5.2-hub`، `minSdk=24`، `targetSdk=36`، غیرقابل‌دیباگ و امضای Scheme v2 با گواهی `e8a9dec1977df7b260a99979d3c58867d01a00f5dfc587034e33513d868549f5` تأیید شدند (Driver `912bf067…084c756e`، Hub `6eaa747c…02fbbd0d`). `assets/barpro_hub_install.json` در هیچ‌کدام نیست؛ DEX شامل `http://87.107.160.251/api/v1/otp/sms-forwarder`، `09966567754`، `09047119812`، `X-BarPro-Bootstrap-Reason`، `sim_origin_mismatch` و `OverwritingInputMerger` و فاقد `https://87.107.160.251` است. ۲۱۶ ورودی سورس در `releases/v2.5.2/SOURCE_INPUTS.json` ثابت است.
- **Lint:** گزارش‌های به‌روز `driverDebug` (`0 errors`, ۹۸ هشدار) و `hubDebug` (`0 errors`, ۹۹ هشدار) با موفقیت ساخته شدند؛ هشدارها باقی‌مانده‌اند.
- **سرورها:** هر ۹ میزبان BarPro سالم و روی بک‌اند `01bae120747244c81ad61516693a51a3a9bad6c9` (برابر `origin/main` مخزن `BarPro-main`) بودند؛ `GET http://87.107.160.251/api/v1/otp/health` پاسخ `200` (`healthy`) داد و بازهٔ `6004a6b6..01bae120` هیچ تغییری در کد فورواردر سمت سرور نداشت. توزیع Forward BarPro در 2.5.x از GitHub Release است و میزبان APK روی سرورها وجود ندارد.
- **محدودیت:** `backend/tests` روی این مک اجرا نشد چون `fastapi`/`pydantic` نصب نیستند؛ نصب روی گوشی واقعی، دریافت SMS واقعی و صدور بارنامه در UTCMS نیز جزو این پذیرش نیستند.

## تحویل محلی 2.5، کد 19 — 2026-12-09

در ۲٫۵، مسیرهای راننده و هاب به `http://87.107.160.251` روی پورت ۸۰ وصل می‌شوند. فعال‌سازی با سیم‌کارت ثبت‌شدهٔ راننده و بستهٔ خصوصی یک‌بارمصرف هاب، نیازی به تایپ آدرس یا کلید ندارند. ارسال OTP و بازیابی صف پس از فعال‌سازی در پس‌زمینه ادامه دارند. [راهنمای نصب](INSTALL_2_5.fa.md) و [گزارش و حدود راستی‌آزمایی](RELEASE_2_5.fa.md) مربوط به این تحویل‌اند و با 2.5.1 و سپس 2.5.2 جایگزین شده‌اند.

## انتشار عمومی پیشین روی GitHub: 2.1.15، کد 18 — 2026-12-08

این نسخه پیش از 2.5.2 آخرین انتشار عمومی بود. نسخه‌های رسمی Driver و Hub با قرارداد یکسان OTP (کدهای ۵ و ۶ رقمی UTCMS در ورود پیامک، ولت، انتظار و تزریق)، تشخیص وضعیت `duplicate` به‌عنوان تحویل موفق، پاسخ احرازشدهٔ `HEALTH_CHECK` با `ready`، رابط فعال‌سازی گام‌به‌گام راننده با تشخیص آمادگی سرور و اثبات زندهٔ `BPA1` در `SmsReceiver` هاب بدون تأخیر WorkManager در [انتشار v2.1.15](https://github.com/amir-hdri/SMS-Forwarder-Pro/releases/tag/v2.1.15) منتشر شده‌اند (`versionCode=18`، امضای `e8a9dec1977df7b260a99979d3c58867d01a00f5dfc587034e33513d868549f5`). ۷۳۲ آزمون JVM (۷۲۹ پاس، ۰ خطا، ۳ skip اختیاری loopback) و ۴ واریانت Lint با ۰ خطا و ۸۸ هشدار پاس شده‌اند. [راهنمای نصب 2.1.15](INSTALL_2_1_15.fa.md)، [گزارش انتشار 2.1.15](RELEASE_2_1_15.fa.md) و [پوشه انتشار v2.1.15](releases/v2.1.15/) مرجع همان انتشار عمومی‌اند. این اعداد snapshot همان انتشارند؛ تگ `v2.1.15` روی سورس `ae2fbfa823b4e7de5b8da3ac5c9571cdedb791c4` ثابت مانده است.

## انتشارهای تاریخی (فایل‌های انتشار آن‌ها دیگر در مخزن نگه داشته نمی‌شود)

بخش‌های زیر snapshotهای تاریخ‌دارند و آخرین وضعیت مخزن نیستند؛ تگ‌های `v2.1.15` و `v2.5.2` در مخزن/GitHub هستند و تحویل‌های 2.5/2.5.1 محلی بوده‌اند.

### 2.1.14، کد 17 — 2026-11-27 (حذف‌شده)

نسخه‌های رسمی Driver و Hub با ارسال ساختاریافته `sim_index` و `hub_target_phone` از اپ `Hub` (رفع باگ نسبت دادن پیامک‌های `SIM 1 (Sub #2)` / `Sub #12` به سیم‌کارت اشتباه)، همراه با اصلاحات 2.1.13 منتشر شده بودند (`versionCode=17`). ۶۷۹ آزمون JVM (۶۷۶ پاس، ۰ خطا، ۳ skip اختیاری loopback) و ۴ واریانت Lint با ۰ خطا ثبت شده بود. فایل‌های این انتشار پس از 2.1.15 پاکسازی شدند.

### 2.1.13، کد 16 — 2026-11-27 (حذف‌شده)

رفع باگ ارسال مستقیم OTP از اپ `Hub` (`forwardMessage` با `requireRecipient = false` و ارسال `hub_numbers`)، پشتیبانی از «کد تایید» و سرشماره‌های `5000`/`9000` دارای کلیدواژه باربری در `SmsParser`، و ثبت لاگ `SKIPPED` هنگام خطای `Keystore` (`versionCode=16`، ۶۷۸ آزمون JVM: ۶۷۵ پاس، ۰ خطا، ۳ skip). فایل‌های این انتشار پاکسازی شدند.

### 2.1.12، کد 15 — 2026-11-26 (حذف‌شده)

اصلاح قانون R8 (`OverwritingInputMerger.<init>`)، همگام‌سازی `ServerClock`، ماندگاری `RemoteConfig` و ارتباط مستقیم HTTP مرکزی (`http://87.107.160.251`)؛ رفع اجرا نشدن ورکرهای `WorkManager` در Release و تأیید روی شبیه‌ساز Android 16 (`versionCode=15`، ۶۷۳ آزمون JVM: ۶۷۰ پاس، ۰ خطا، ۳ skip؛ ۴ واریانت Lint با ۰ خطا). فایل‌های این انتشار پاکسازی شدند.

### 2.1.10، کد 13 — 2026-11-25 (حذف‌شده)

ورودی‌های ساخت تأییدشده (۱۹۸ ورودی اندروید بدون تغییر)، امضای نگه‌داشته‌شده و ارتباط مستقیم HTTP مرکزی (`http://87.107.160.251`) (`versionCode=13`، ۶۶۳ آزمون JVM: ۳۶۱ Driver + ۳۰۲ Hub بدون خطا یا skip؛ ۴ واریانت Lint با ۰ خطا). فایل‌های این انتشار پاکسازی شدند.

### ۲.۱.۹، کد ۱۲ — ۲۰۲۶-۱۱-۲۱ (حذف‌شده از GitHub)

[انتشار v2.1.9](https://github.com/amir-hdri/SMS-Forwarder-Pro/releases/tag/v2.1.9) با ده دارایی، ۲۰ دریافت واقعی tag/latest، ۶۱۲ آزمون JVM (سه loopback اختیاری اجرا نشده) و چهار lint با ۰ خطا/۸۲ هشدار ثبت شد. ۲۰۳ ورودی پایهٔ ثابت و R8 با دامنهٔ مستقل شمرده شدند. [نصب](INSTALL_2_1_9.fa.md)، [گزارش](RELEASE_2_1_9.fa.md) و `PUBLICATION.json` (دارایی انتشار GitHub در آن تاریخ؛ پوشهٔ `releases/v2.1.9/` اکنون در مخزن نیست) در زمان انتشار مرجع بودند. APK عمومی Hub برای هاب‌های قبلاً راه‌اندازی‌شده بود و Hub قدیمی به فایل سازمانی خارج از Git/public نیاز داشت. نصب گوشی، دریافت SMS واقعی و صدور تازه در این تحویل مشاهده نشده‌اند.

### نسخهٔ ۲.۱.۸، کد ۱۱ — ۲۰۲۶-۱۱-۱۶

نسخهٔ Driver و Hub با ورودی‌های ساخت ثابت و همان امضای نصب قبلی [منتشر شده‌اند](https://github.com/amir-hdri/SMS-Forwarder-Pro/releases/tag/v2.1.8). [راهنمای نصب](INSTALL_2_1_8.fa.md) و [گزارش هدف تغییرات و شواهد](RELEASE_2_1_8.fa.md) مرجع این نسخه‌اند. شمارهٔ واردشده درخواست هویت است؛ اولین فعال‌سازی به تأیید واقعی سیم‌کارت و هاب نیاز دارد. بازیابی پس‌زمینه فقط درخواست ذخیره‌شده را ادامه می‌دهد و توقف قبلی را حفظ می‌کند. فایل‌های `releases/v2.1.8/` دیگر در مخزن نیستند؛ اعداد ۲۰۱ ورودی/۵۷۶ آزمون و ۳۱۰+۲۶۶ snapshot همان تاریخ‌اند.

بخش‌های نسخه‌های قبلی در ادامه، گزارش‌های تاریخ‌دار هستند. ادعاهای قدیمیِ فعال‌سازی کمتر از یک ثانیه، انتشار ۲.۱.۶ برای هر دو نقش یا REPLACE برای همهٔ بازیابی‌ها، شاهد انتشار و رفتار ۲.۱.۸ نیستند؛ آخرین انتشار عمومی خوانده‌شده پیش از 2.1.8، نسخهٔ v2.1.5 بود.

## انتشار 2.1.6، کد 9 — 2026-11-15 (تاریخی)

نسخه پایدار 2.1.6 برای هر دو نقش Driver و Hub عرضه شده است. در این نسخه:

- **ورود مستقیم شماره همراه راننده**: در صفحه راننده (`ManagedDriverScreen.kt`)، کادر ورود شماره موبایل ۱۱ رقمی ایرانی (`09xxxxxxxxx`) با پشتیبانی از ارقام فارسی (`۰۹...`) و پیش‌شماره بین‌المللی (`+98`) اضافه شد تا راننده بتواند بدون وابستگی به پیامک‌های نامرئی، مستقیماً به سرور بارپرو متصل شود. (ادعای «کمتر از ۱ ثانیه» در آن تاریخ snapshot است و شاهد فعلی نیست؛ در 2.5.1 فعال‌سازی با اثبات سیم‌کارت و انتظار سرور انجام می‌شود.)
- **رفع قفل تسک‌های WorkManager**: سیاست زمان‌بندی ورکر برای بازیابی به `KEEP` و برای بازتلاش صریح کاربر به `REPLACE` تغییر یافت (`DriverBootstrapWorker.kt`).
- **حذف چرخه قفل خودکار بدو ورود**: چرخه خودکار ناخواسته که در بدو باز شدن برنامه کاربر را در اسپینر معطل می‌کرد حذف شد و رابط کاربری بلافاصله آماده تعامل است.
- **مسیر پشتیبان فعال‌سازی خودکار**: دکمه فعال‌سازی خودکار از طریق سیم‌کارت به عنوان مسیر جایگزین حفظ شده است.
- جزئیات آرشیوی: [RELEASE_2_1_6.md](RELEASE_2_1_6.md).

## انتشارهای 2.1.4 (کد 7) و 2.1.5 (کد 8) — تاریخی

- **2.1.4** (۲۰۲۶-۱۱-۰۳): انتشار عمومی Driver/Hub با فعال‌سازی خودکار نامزد بدون تایپ شماره و نصب خصوصی یک‌بارمصرف هاب؛ رسید در [RELEASE_2_1_4.md](RELEASE_2_1_4.md).
- **2.1.5** (۲۰۲۶-۱۱-۱۱): اصلاح بازیابی به‌روزرسانی و نمایش صادقانهٔ وضعیت عملیاتی؛ رسید در [RELEASE_2_1_5.md](RELEASE_2_1_5.md).
- **2.1.2/2.1.3** (تاریخی): فعال‌سازی خودکار بدون ورود شماره و اصلاح قرارداد هاب؛ سند [AUTOMATIC_ACTIVATION.md](AUTOMATIC_ACTIVATION.md) و [HUB_CREDENTIAL_VERIFICATION.md](HUB_CREDENTIAL_VERIFICATION.md) snapshot همان تاریخ‌اند.

[![Android Platform](https://img.shields.io/badge/Platform-Android%207.0%2B%20%28API%2024%2B%29-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Language-Kotlin%202.2-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/UI-Jetpack%20Compose%20%26%20Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![Backend](https://img.shields.io/badge/Backend-FastAPI%20%26%20Python%203-009688?logo=fastapi&logoColor=white)](https://fastapi.tiangolo.com)
[![Redis Vault](https://img.shields.io/badge/Vault-Redis%20Pub%2FSub%20%2B%20Streams-DC382D?logo=redis&logoColor=white)](https://redis.io)
[![RPA Automation](https://img.shields.io/badge/RPA-Playwright%20Page%20Contract-45BA4B?logo=playwright&logoColor=white)](https://playwright.dev)
[![Architecture](https://img.shields.io/badge/Architecture-Clean%20%2B%20MVVM%20%2B%20Async%20Vault-FF6F00)](ARCHITECTURE.md)
[![Compatibility Audit](https://img.shields.io/badge/Audit-BarPro%20Compatibility%20Snapshot%202026--10-11-00C853)](BarPro_Forwarder_Compatibility_Audit.xlsx)

> **Forward BarPro** نسخه بازطراحی‌شده، فوق‌العاده سبک، راننده‌محور و کاملاً منطبق بر پلتفرم جامع بارپرو ([`BarPro-main`](https://github.com/amir-hdri/BarPro)) است. این اپلیکیشن با هدف دریافت بلادرنگ پیامک‌های حاوی کد تایید (OTP) صدور بارنامه سامانه‌های برخط کشوری (UTCMS) و مخابره بی‌درنگ به وب‌هوک اتوماسیون بارپرو بدون هرگونه پیچیدگی فنی برای راننده طراحی شده است.

---

## 🌟 ویژگی‌های نسخه جدید (Forward BarPro)

### ۱. رابط کاربری اختصاصی راننده (Driver-Centric Simplified UX)
* **جداسازی تنظیمات فنی از داشبورد**: آدرس سرور، تنظیمات و توکن از صفحه اصلی برداشته و به شیت تنظیمات «مشخصات راننده و وضعیت سامانه» منتقل شده‌اند. این فیلدها **حذف نشده‌اند** و همچنان برای کارکرد برنامه الزامی‌اند؛ `BarProContract.configurationError` بدون آدرس معتبر، توکن و شناسهٔ راننده (در صورت نیاز) ارسال را متوقف می‌کند.
* **حذف دسته‌بندی‌ها و متن خام پیام‌ها**: داشبورد راننده از نمایش متن پیامک‌های دریافتی، لیست سرشماره‌ها و تگ‌های دسته‌بندی پاک‌سازی شده و با ۳ شمارنده آماری تمیز و خوانا جایگزین شده است:
  * **کل کدهای دریافتی** (`totalCount`)
  * **ارسال موفق به سرور** (`successCount`)
  * **صف معوقه آفلاین** (`pendingCount`)
* **چک‌لیست هوشمند مجوزها**: مجوزها در صفحه `PermissionManagerScreen` و کارت داشبورد نمایش داده می‌شوند؛ پس از تایید تیک سبز خورده و در داشبورد مخفی می‌شوند و در پایان پیام «تمامی مجوزهای سامانه تایید شده‌اند» نمایش داده می‌شود. جزئیات واقعی مجوزها در جدول مجوزها آمده است.
* **هشدار بلادرنگ لغو مجوز (`PermissionNotifier`)**: در صورت لغو هر یک از مجوزهای الزامی، اعلان با اولویت بالا با عنوان «نیازمند تایید دسترسی سامانه بارپرو» و متن «دسترسی «...» فعال نیست...» ارسال می‌شود و با لمس آن صفحه مجوزها باز می‌شود.
* **کلید اصلی و وضعیت**: با روشن بودن سوییچ، عبارت «سامانه آنلاین و فعال» و در غیر این صورت «سامانه غیرفعال» نمایش داده می‌شود.

### ۲. هویت بصری رسمی بارپرو (Official BarPro Brand Identity)
* **عنوان برنامه**: نام اپلیکیشن نصب‌شده، هدر و کشوی برنامه‌ها رسماً **Forward BarPro** است (`strings.xml`).
* **آیکون لانچر اختصاصی**: آیکون Adaptive تیره و مدرن با لوگوی رسمی وکتور بارپرو (کامیون گرادیان بنفش/فیروزه‌ای به همراه ۴ خط سرعت).
* **پالت رنگی هماهنگ با وب‌اپ بارپرو**:
  * رنگ پس‌زمینه تیره: `Slate-950` (`#030712`) و کارت‌ها: `Slate-900` (`#0F172A`)
  * رنگ اصلی برند: `Cyan-500` (`#06B6D4`)
  * رنگ وضعیت فعال و موفقیت: `Emerald-500` (`#10B981`)
  * رنگ خطا و قطع ارتباط: `Rose-500` (`#F43F5E`)

### ۳. انطباق ۱۰۰٪ با پروتکل وب‌هوک بارپرو (`BarPro-main`)
* **مسیر رسمی وب‌هوک (Central HTTP 80)**: `POST http://87.107.160.251/api/v1/otp/sms-forwarder` یا الیاس `/api/v1/otp/webhook`؛ الیاس‌های شماره‌دار `/sms-forwarder/{phone}` و `/webhook/{phone}` نیز وجود دارند. `BarProContract.configurationError` مسیر را از میان `sms-forwarder`، `webhook`، `sms-gateway` یا مسیر شماره‌دار آن‌ها می‌پذیرد.
* **ترنسپورت**: فقط میزبان مرکزی `87.107.160.251` روی HTTP پورت ۸۰ مجاز است (`ManagedTransport`، `network_security_config.xml`)؛ دیگر میزبان‌ها باید HTTPS باشند. در APKهای Release گزینهٔ `allowCleartextTransport` برای پیکربندی‌های قدیمی حفظ شده، ولی سیاست شبکه فقط HTTP میزبان مرکزی را باز می‌گذارد.
* **احراز هویت استاندارد**: ارسال توکن در هدر `X-OTP-Webhook-Token: <OTP_WEBHOOK_SECRET>`؛ سرور هدرهای `X-Forwarder-Secret`، `X-Webhook-Token` و `X-Gateway-Secret` را نیز با همان مقدار می‌پذیرد و اگر چند هدر مقدار متفاوت داشته باشند `401` می‌دهد. در نقش Driver، `SmsForwarderClient` آدرس را در صورت معتبر بودن توکن ۶۴ رقمی هگز به مسیر شماره‌دار `/sms-forwarder/<phone>` تبدیل می‌کند. در نقش Hub با توکن `HUB1_<16hex>_<64hex>`، هر درخواست با `HubRequestAuth` و هدرهای `X-OTP-Hub-Signature` (امضای RSA روی `barpro-hub-request-v1\n<device>\n<METHOD>\n<path>\n<timestamp>\n<nonce>\n<SHA256(body)>`)، `X-OTP-Hub-Device`، `X-OTP-Hub-Timestamp` (از `ServerClock.calibratedNow(context)`) و `X-OTP-Hub-Nonce` امضا می‌شود.
* **هدرهای هویتی**: ارسال `X-Driver-Phone` و `X-Device-Id`؛ در نقش Hub هدرهای `X-App-Role: HUB` و فیلدهای `app_role`، `hub_numbers` و در صورت تشخیص `hub_target_phone` نیز افزوده می‌شوند.
* **قالب استاندارد پکت**: بدنه JSON بدون رمزنگاری سفارشی، با فیلدهای `event` (`SMS_RECEIVED` یا `HEALTH_CHECK`)، `driver_phone`، `sender`، `text`، `timestamp`، `device_id`، `sim_slot` و در صورت تشخیص `sim_index`. در نقش Driver، `text` به `"کد ورود: <OTP>"` تبدیل می‌شود؛ در نقش Hub متن کامل پیامک رله می‌شود.
* **پاسخ سرور**: `{"success": true, "status": "success"|"duplicate"|"no_otp", "phone": "09…", "message": "...", "otp_detected": true|false, "is_duplicate": false|true}`. کلاینت `status: "duplicate"` را وقتی انتظار `success` دارد تحویل موفق می‌داند. پاسخ `HEALTH_CHECK` احراز‌شده `status: "ready"` است. سرور هیچ‌گاه OTP خام را در پاسخ برنمی‌گرداند.
* **عدم پذیرش بدنهٔ رمزنگاری‌شده**: فیلد `encrypted` در هیچ‌یک از دو سمت استفاده نمی‌شود؛ `BarProContract.configurationError` وقتی `isEncryptionEnabled` روشن باشد ارسال را متوقف می‌کند. اصالت پاکت رله با امضای HMAC-SHA256 تأمین می‌شود، ولی توکن و کد در مسیر HTTP مرکزی رمزنگاری نمی‌شوند؛ محدودسازی شبکه به درگاه (فایروال / IP مجاز) بخشی از طرح است.
* **ساعت و اسکو**: `BarProContract.isTimestampAcceptable` پنجرهٔ دریافت را ۳۰۰ ثانیه و اسکیو آینده را ۳۰ ثانیه می‌گذارد؛ `ServerClock` اختلاف ساعت را از هدر `Date` پاسخ سرور می‌گیرد، در SharedPreferences نگه می‌دارد و در صورت اختلاف کمتر از ۱۵ ثانیه صفر و از ۳۰ ثانیه به بالا اعمال می‌کند. زمان مبدأ پیامک هرگز با ساعت تخمینی جایگزین نمی‌شود.
* **قواعد OTP**: در همهٔ مسیرها (`OtpExtractor`، `SmsParser`، `OTP_LENGTHS = (5, 6)` در `backend/app/schemas/rpa.py`، ولت Redis، `wait_for_otp` و تزریق در صفحه) فقط کد ۵ یا ۶ رقمی معتبر است؛ کد ۴ و ۷ رقمی و غیررقمی رد می‌شود. کد ۵ رقمی در گوشی فقط با برچسب/کلیدواژه OTP استخراج می‌شود و قالب‌های قدیمی ۶ رقمی حفظ شده‌اند. پیامک تأیید بارنامه بدون کد OTP ارسال نمی‌شود و OTP پیامک‌های بانکی/تبلیغاتی فیلتر می‌شود.
* **جبران اسکیو ساعت و تغییر ساعت تابستانی ایران**: در سرور `sms_received_at` زمان آینده تا ۹۰ ثانیه و انقضای پیش‌فرض ۱۸۰ ثانیه (`UTCMS_OTP_TTL_SECONDS`) را اعمال می‌کند و زمان ورود را به `min(timestamp, now)` کاهش می‌دهد؛ در گوشی `ServerClock` و `BarProContract` اختلاف ساعت/اسکیو را مدیریت می‌کنند. تلورانس ۱ ساعته در `ProductionFixesVerificationTest` آزموده می‌شود.

### ۴. تاب‌آوری در شرایط جاده‌ای و پس‌زمینه (Zero-Loss Reliability)
* **سرویس فورگراند مداوم**: `SmsForwarderService` با نوع‌های `remoteMessaging|dataSync` و اعلان ماندگار، با `START_STICKY`.
* **قفل بیداری اندروید (Partial WakeLock)**: در `SmsReceiver` هنگام پردازش پیامک ۱۰ ثانیه، در `enqueueActivation` برای اثبات هاب ۱۵ ثانیه و در `HeartbeatAlarmReceiver` برای هارت‌بیت ۲۵ ثانیه قفل بیداری گرفته می‌شود.
* **صف آفلاین Transactional Outbox**: ذخیره‌سازی پیام‌های ناموفق در Room (نسخهٔ schema 11) و ارسال مجدد با `WorkManager` (`SmsSyncWorker` با `KEEP`، حداقل تأخیر ۵ ثانیه برای ارسال فوری/بازیابی، سقف ۵ تلاش) پس از اتصال اینترنت.
* **شروع خودکار پس از روشن شدن گوشی (`BootReceiver`)**: فعال‌سازی سرویس پس از `BOOT_COMPLETED`، `QUICKBOOT_POWERON` و `MY_PACKAGE_REPLACED`.
* **fallback پیامک راننده**: اگر HTTP ناموفق/قابل‌بازتلاش باشد و `primarySmsRelayEnabled` یا `enableSmsFallback` فعال باشد، پاکت امضاشدهٔ `BP1#<phone>#<timestamp>#<code>#<signature>` با پیامک GSM به شمارهٔ هاب هم‌اپراتور فرستاده می‌شود؛ `429` باعث fallback نمی‌شود و توقف/رضایت/به‌روزرسانی اجباری کنترل می‌شوند. وضعیت‌های `SMS_DISPATCHED`، `SMS_SENT`، `SMS_DELIVERED` با رسید سرور (`OTP_RECEIPT_STATUS`) تأیید یا رد می‌شوند.
* **رله هاب**: هاب پاکت `BP1#...` را با `MessageDigest.isEqual`/HMAC بررسی می‌کند، در Room outbox نگه می‌دارد و به `/api/v1/otp/sms-gateway` می‌فرستد؛ در نقش Hub، پیامک OTP مستقیم نیز با `hub_numbers` و `hub_target_phone` به `/sms-forwarder` ارسال می‌شود.
* **فعال‌سازی**: اثبات زندهٔ `BPA1#<nonce>` در `SmsReceiver` هاب به‌صورت inline (بدون تأخیر WorkManager) و همچنین کار یکتای `KEEP` با `initialDelay=5s`؛ `BootstrapProofDebounce` از اثبات تکراری در ۶۰ ثانیه جلوگیری می‌کند. جزئیات در [ACTIVATION_ENROLLMENT.md](ACTIVATION_ENROLLMENT.md).

---

## 🛠️ جعبه‌ابزار و فناوری‌های پروژه (Tech Stack)

| لایه | فناوری / ابزار | نسخه / توضیحات |
|---|---|---|
| **کلاینت اندروید** | Kotlin 2.2.10 & Coroutines Flow | `gradle/libs.versions.toml`؛ `minSdk=24` (Android 7.0+)، `compileSdk`/`targetSdk=36`، Java 11 source، بیلد با JDK 21 |
| **رابط کاربری موبایل** | Jetpack Compose (BOM 2024.09.00) & Material 3 | تم Slate/Cyan رسمی بارپرو با پشتیبانی کامل RTL |
| **دیتابیس محلی کلاینت** | AndroidX Room 2.7.0 & KSP 2.3.6 | الگوی Transactional Outbox، schema version 11، مهاجرت‌های ۶→۱۱ |
| **زمان‌بندی پس‌زمینه موبایل** | AndroidX WorkManager 2.9.1 | صف همگام‌سازی با بازتلاش نمایی (`MAX_ATTEMPTS=5` در `SmsDispatch`؛ ۶ تلاش در `HubInstallWorker`/`SmsSyncWorker`) |
| **کلاینت شبکه موبایل** | OkHttp 4.12.0 | ارتباطات REST با قرارداد `BarProContract` و امضای هدر `HubRequestAuth` |
| **سرویس وب بک‌اند** | Python 3 & FastAPI | `backend/app/main.py`؛ مسیرهای `/api/v1/otp/...` و `/api/v1/rpa/...` (این بک‌اند محلی جایگزین BarPro-main نیست) |
| **صندوق و توزیع رویداد** | Redis (Vault، Pub/Sub، Streams) | کلیدهای `rpa:otp:{key}`، کانال `rpa:otp:channel:{key}`، idempotency `rpa:otp:idempotency:{fp}` و stream `rpa:otp:stream`؛ در نبود Redis واقعی، مدیر حافظهٔ درون‌فرایندی دارد |
| **اتوماسیون مرورگر و وب** | Playwright page interface (Async Python) | `waybill_enhanced.py` روی `page.locator/fill` کار می‌کند؛ درایور مرورگر واقعی در `BarPro-main` است |
| **تست‌های خودکار** | JUnit 4, Robolectric 4.16.1, Roborazzi 1.59.0 | snapshot ۲۰۲۶-۱۲-۲۵: Driver ۴۵۴ (۲ skip) + Hub ۳۸۶ (۱۱ skip) = ۸۴۰ مورد، ۸۲۷ پاس، ۰ خطا؛ CI فقط JVM و lint دیباگ را اجرا می‌کند |

---

## 📡 مشخصات درخواست وب‌هوک بارپرو (BarPro Webhook Contract)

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

### پاسخ استاندارد سرور بارپرو (200 OK):
```json
{
  "success": true,
  "status": "success",
  "phone": "0912***4567",
  "message": "OTP accepted",
  "otp_detected": true,
  "is_duplicate": false
}
```

نسخهٔ کامل قرارداد، کدهای خطا، هدرهای replay و تفاوت بک‌اند محلی با BarPro-main در [API_DOCUMENTATION.md](API_DOCUMENTATION.md) آمده است.

---

## 🔒 جدول مجوزهای مانیفست اندروید (Permissions)

| نام دسترسی | دلیل استفاده فنی | وضعیت در چک‌لیست راننده |
|---|---|---|
| `RECEIVE_SMS` | دریافت بلادرنگ پیامک‌های بارنامه برخط و کدهای تایید | **الزامی** |
| `SEND_SMS` | ارسال پیامک OTP/فالبک اضطراری به مودم سرور یا سیم‌کارت هاب | **الزامی برای راننده** (`DRIVER`)، بدون نیاز در هاب |
| `READ_PHONE_STATE` | انتخاب سیم هم‌شبکه برای فالبک/رله و تشخیص خودکار شماره راننده از سیم‌کارت (`line1Number`) | **اختیاری** (برای فعال‌سازی خودکار/دو سیم‌کارت) |
| `READ_PHONE_NUMBERS` | خواندن شمارهٔ خود سیم‌کارت برای انتخاب سیم درست اثبات فعال‌سازی و ارسال پیامک تأیید از همان سیم | **الزامی برای راننده** (API 26+) |
| `POST_NOTIFICATIONS` | نمایش اعلان سرویس فورگراند و هشدارهای قطع دسترسی | **الزامی** (API 33+) |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | ممانعت از توقف سرویس در سفرهای طولانی جاده‌ای | **توصیه‌شده** (اختیاری) |
| `FOREGROUND_SERVICE`، `FOREGROUND_SERVICE_DATA_SYNC`، `FOREGROUND_SERVICE_REMOTE_MESSAGING` | اجرای پیوسته سرویس دریافت در پس‌زمینه | **سیستمی** |
| `RECEIVE_BOOT_COMPLETED` | فعال‌سازی خودکار سرویس پس از روشن شدن گوشی راننده | **سیستمی** |
| `INTERNET`، `ACCESS_NETWORK_STATE`، `CHANGE_NETWORK_STATE` | ارتباط با سرور مرکزی و انتخاب شبکهٔ سلولار غیرVPN هنگام فعال بودن VPN | **سیستمی** |
| `WAKE_LOCK`، `SCHEDULE_EXACT_ALARM` | WakeLock کوتاه‌مدت دریافت پیامک/اثبات فعال‌سازی/هارت‌بیت و زمان‌بندی هارت‌بیت | **سیستمی** |
| `REQUEST_INSTALL_PACKAGES`، `UPDATE_PACKAGES_WITHOUT_USER_ACTION` | به‌روزرسانی امن APK بدون فروشگاه | **سیستمی** (اعلان نصب در صورت نیاز) |

> `READ_SMS` عمداً در مانیفست **اعلام نشده** و در چک‌لیست درخواست نمی‌شود؛ برنامه متن پیامک را از Intent دریافت می‌کند و SMS Provider را query نمی‌کند. سرویس اختیاری `SmsNotificationListener` فقط برای پشتیبان/رصد اعلان است و رکورد آن با `simSlot = "Notification Listener"` به‌عنوان `SKIPPED` ثبت می‌شود، نه مدرک فرستنده/سیم‌کارت.

---

## 🔀 دو فلور مجزا: راننده و هاب (Driver / Hub Relay Topology)

برنامه در دو فلور Gradle (`role`: `driver` و `hub`) ساخته می‌شود.
**هر دو فلور از همان سورس‌ست `app/src/main` کامپایل می‌شوند** و رابط کاربری مشترکی دارند؛ تفاوت‌شان `applicationId`، پسوند `versionName`، و فیلدهای `BuildConfig` (`APP_ROLE`، `DEFAULT_ENDPOINT_URL`، `DEFAULT_CONFIG_URL`، `DEFAULT_UPDATE_URL`، `DEFAULT_HUB_PHONE_MCI`/`IRANCELL`، `DEFAULT_WEBHOOK_TOKEN` و `HAS_PRIVATE_HUB_PROFILE`) است. تنها دارایی‌های فلور در `app/src/driver/assets/` و `app/src/hub/assets/` قرار دارند (اسناد امضاشدهٔ کانال آفلاین و در صورت تنظیم، دارایی یک‌بارمصرف نصب خصوصی هاب).

| فلور | `applicationId` | نقش |
| :--- | :--- | :--- |
| `driver` | `ir.barpro.fleet.smsforwarder.driver` | پیامک OTP را استخراج و ابتدا به‌صورت HTTP به سرور مرکزی (`http://87.107.160.251/api/v1/otp/sms-forwarder/<phone>`) می‌فرستد؛ در صورت خطای قابل‌بازتلاش HTTP (به‌جز `429`) و فعال بودن مسیر، پاکت امضاشدهٔ `BP1#...` را با پیامک GSM به هاب هم‌اپراتور می‌فرستد. برای فعال‌سازی اولیه اینترنت لازم است؛ برای ارسال روزمره HTTP اولویت دارد. |
| `hub` | `ir.barpro.fleet.smsforwarder.hub` | پاکت `BP1#...` را از هر فرستنده دریافت و امضای HMAC را محلی بررسی می‌کند، در outbox دیتابیس Room نگه داشته و به `POST http://87.107.160.251/api/v1/otp/sms-gateway` تحویل می‌دهد. OTPهای مستقیم دریافت‌شده روی هاب را با `hub_numbers` و `hub_target_phone` به `/api/v1/otp/sms-forwarder` نیز ارسال می‌کند. |

### قالب پاکت امضاشده

```
BP1#<phone>#<timestamp>#<code>#<signature>
```

`signature` = ۱۶ بایت نخست `HMAC-SHA256(secret, "BP1#phone#timestamp#code")` به صورت هگز (۳۲ کاراکتر). `code` می‌تواند کد ۵ یا ۶ رقمی، `TEST` یا `HEALTH_CHECK` باشد. مقایسه در سمت هاب با `MessageDigest.isEqual` (زمان‌ثابت) و در سمت سرور با `hmac.compare_digest` انجام می‌شود. سرور هم امضای سراسری قدیمی و هم امضای مشتق‌شدهٔ `barpro-driver-v1:<phone>` را می‌پذیرد. پاکتی که امضایش معتبر نباشد پیش از اشغال صف دور ریخته می‌شود.

### مسیردهی درون‌شبکه‌ای و فیل‌اور دو سیم‌کارته

`CarrierDetector.resolveHubNumbers` ابتدا پیش‌فرض‌های زمان بیلد و در غیر این صورت تنظیمات اپراتور را
حل می‌کند:

| سیم‌کارت هاب | پیش‌فرض بیلد (اختیاری) | تنظیم در برنامه |
| :--- | :--- | :--- |
| همراه اول | `-PBARPRO_HUB_PHONE_MCI` | «شماره سیم‌کارت ۱ هاب — همراه اول» (`fallbackServerPhoneNumber`) |
| ایرانسل | `-PBARPRO_HUB_PHONE_IRANCELL` | «شماره سیم‌کارت ۲ هاب — ایرانسل» (`hubIrancellPhoneNumber`) |

سپس `resolveRoute` سیم‌کارت هم‌اپراتور راننده را `primary` و دیگری را `failover` قرار می‌دهد. در صورت ورود جابه‌جای فیلدها توسط اپراتور، سیستم بر اساس پیش‌شماره واقعی سیم‌کارت‌ها تصحیح خودکار انجام می‌دهد و در صورت ناشناخته بودن اپراتور راننده، اولویت به همراه اول (پوشش جاده‌ای سراسری) داده می‌شود. `CarrierRoutingTable` با Longest-Prefix Match کار می‌کند و `CarrierDetector.sameCarrierGroup` گروه‌های همراه اول و ایرانسل را تشخیص می‌دهد.

> ⚠️ **تا وقتی هر دو شماره پر نشده باشند، ارسال به یک شماره تنزل می‌یابد و فیل‌اور عملاً غیرفعال است.**
> شرط فیل‌اور در مخزن نیازمند `failover != primary` است.

### حداقل تنظیمات لازم برای فلور راننده

در نصب‌های دارای پیکربندی ذخیره‌شده یا فعال‌سازی با سیم‌کارت، راننده نیازی به تایپ آدرس/کلید ندارد. برای پیکربندی دستی یا بازیابی بدون پروفایل فعال‌سازی، سه مقدار الزامی است:

1. **توکن وب‌هوک** — کلید امضای پاکت (`SmsRelayHelper`) یا توکن ۶۴ رقمی هگز دریافتی از فعال‌سازی. بدون آن سرور پاسخ `401` می‌دهد.
2. **شماره سیم‌کارت هاب** — چون پیش‌فرض بیلد ممکن است خالی باشد و مقدار از تنظیمات خوانده می‌شود. خالی بماند،
   `canSendSms` برابر `false` شده و **هیچ پیامکی ارسال نمی‌شود**.
3. **`driverPhone`** — برای تشخیص اپراتور و ساخت پاکت (در صورت خالی بودن، برنامه ابتدا تلاش می‌کند شماره را مستقیماً از سیم‌کارت سخت‌افزاری دستگاه بازخوانی کند).

در 2.5.1/2.5.2 فعال‌سازی خودکار با `BPA1#<nonce>` و پاسخ رمز‌شدهٔ سرور، این مقادیر را خودکار تنظیم می‌کند؛
جزئیات در [ACTIVATION_ENROLLMENT.md](ACTIVATION_ENROLLMENT.md) آمده است.

### ترنسپورت و هارت‌بیت (وضعیت واقعی)

- ترنسپورت تعیین‌شده این استقرار **HTTP روی پورت ۸۰** است (`http://87.107.160.251`). در `network_security_config.xml` فقط همین میزبان اجازهٔ cleartext دارد؛ دیگر میزبان‌ها HTTPS هستند و `ManagedTransport.permitsForwarderTransport` آن را اعمال می‌کند. پیش‌فرض `allowCleartextTransport` در مدل `false` است و فعال‌سازی/فعال‌سازی خودکار برای آدرس HTTP آن را روشن می‌کند؛ گزینهٔ legacy فقط برای تنظیمات قدیمی حفظ شده است.
- پیامد امنیتی که باید پذیرفته شود: اصالت پاکت `BP1#...` با امضای HMAC-SHA256 تأمین و دستکاری آن
  رد می‌شود، اما **توکن وب‌هوک و کد OTP روی شبکه رمزنگاری نمی‌شوند**. محدودسازی دسترسی شبکه به
  درگاه (فایروال/IP مجاز) بخشی از طرح است، نه اختیاری.
- بازه هارت‌بیت سلامت از `healthCheckIntervalMinutes` می‌آید: پیش‌فرض **۵ دقیقه**، بازه مجاز
  **۱ تا ۶۰ دقیقه**. هارت‌بیت ۶۰ ثانیه‌ای وجود ندارد.
- `ServerClock` هدر `Date` پاسخ سرور را می‌خواند و اختلاف را در `SharedPreferences` (`barpro_server_clock`) نگه می‌دارد؛ اختلاف کمتر از ۱۵ ثانیه صفر و بین ۱۵ تا ۳۰ ثانیه نادیده گرفته می‌شود و از ۳۰ ثانیه اعمال می‌شود (سقف ۲۴ ساعت).
- `CellularEgress` در گوشی راننده، هنگام فعال بودن VPN، یک شبکهٔ `NOT_VPN` برای ارسال HTTP/فعال‌سازی/هارت‌بیت می‌گیرد و اگر نگرفت fail-closed است؛ این شبکه کشور خروجی را اثبات نمی‌کند و Android VPN lockdown را دور نمی‌زند.

### پروکسی سلولار 4G

استفاده از دیتای گوشی هاب به عنوان Exit Node برای عبور ترافیک صدور سرور **پیاده‌سازی نشده است** —
در این مخزن هیچ کدی برای آن وجود ندارد. مسیر egress سرور همان زنجیره پروکسی Squid در `BarPro-main`
است. `CellularEgress` موجود در این مخزن فقط شبکهٔ سلولار غیرVPN **خود گوشی** را برای درخواست‌های همان دستگاه برمی‌گزیند.

---

## 🚀 کامپایل و اجرای آزمون‌ها

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21

# بیلد هر دو فلور. نام‌گذاری بسته توزیع خودکار است.
./gradlew assembleDriverDebug assembleHubDebug
# خروجی:
#   app/build/outputs/distribution/Forward-BarPro-Driver-driverDebug.apk
#   app/build/outputs/distribution/Forward-BarPro-Hub-hubDebug.apk

# بیلد Release (نیازمند keystore امضا):
./gradlew assembleDriverRelease assembleHubRelease
# خروجی:
#   app/build/outputs/distribution/Forward-BarPro-Driver-driverRelease.apk
#   app/build/outputs/distribution/Forward-BarPro-Hub-hubRelease.apk

# بیلد با شماره‌های هاب از پیش تزریق‌شده (اختیاری، برای ناوگان)
./gradlew assembleDriverDebug \
  -PBARPRO_HUB_PHONE_MCI=09120000001 \
  -PBARPRO_HUB_PHONE_IRANCELL=09350000001

# اجرای آزمون‌های واحد هر دو فلور (snapshot ۲۰۲۶-۱۲-۲۵: ۸۴۰ مورد، ۸۲۷ پاس، ۱۳ skip)
./gradlew --offline testDriverDebugUnitTest testHubDebugUnitTest

# اجرای Lint
./gradlew --offline lintDriverDebug lintHubDebug

# نصب مستقیم روی دستگاه متصل
adb install -r app/build/outputs/distribution/Forward-BarPro-Driver-driverDebug.apk
```

> تعداد آزمون‌ها یک snapshot است، نه یک عدد ثابت. مقدار واقعی را از خروجی همان اجرا گزارش کنید. CI در `.github/workflows/ci.yml` فقط `testDriverDebugUnitTest`, `testHubDebugUnitTest`, `lintDriverDebug` و `lintHubDebug` را روی JDK 21 اجرا می‌کند.

---

## 📑 فهرست مستندات فنی و راهنماها (Documentation Directory)

- 📊 **[ممیزی انطباق با بارپرو (BarPro_Forwarder_Compatibility_Audit.xlsx)](BarPro_Forwarder_Compatibility_Audit.xlsx)**: ماتریس ۵ برگی شامل انطباق وب‌هوک، نیازمندی‌های ۱۰ گانه کاربری (REQ-01 تا REQ-10) و تاب‌آوری پس‌زمینه. این فایل یک snapshot تاریخ‌دار (v2.4، اکتبر ۲۰۲۶) است؛ اعداد آزمون و قاعدهٔ OTP آن قدیمی‌اند و مرجع فعلی، همین README و [RELEASE_2_5_2.fa.md](RELEASE_2_5_2.fa.md) هستند.
- 🏛️ **[معماری فنی سیستم (ARCHITECTURE.md)](ARCHITECTURE.md)**: دیاگرام‌های جریان سرتاسری نسخهٔ 2.5.2، فعال‌سازی، رله هاب، صندوق Redis و قرارداد `BarProContract`.
- 🔌 **[مستندات کامل API سرور (API_DOCUMENTATION.md)](API_DOCUMENTATION.md)**: مشخصات وب‌هوک رسمی، هدرهای احراز هویت، replay protection، قواعد OTP و تفاوت‌های بک‌اند محلی با BarPro-main.
- 📱 **[راهنمای جامع کاربری و استقرار (USER_GUIDE.md)](USER_GUIDE.md)**: راهنمای نصب و راه‌اندازی رانندگان و هاب، فعال‌سازی، مجوزها و عیب‌یابی.
- 📁 **[ساختار کامل پوشه‌ها و فایل‌ها (PROJECT_STRUCTURE.md)](PROJECT_STRUCTURE.md)**: درخت کامل دایرکتوری‌ها، تفکیک کامپوننت‌های اندروید و بک‌اند.
- 🔒 **[سیاست‌های حریم خصوصی و امنیت (PRIVACY_POLICY.md)](PRIVACY_POLICY.md)**: اصول ماسک‌کردن شماره، عدم ذخیره پیام‌های شخصی و تفکیک مجوزها.
- 🤖 **[راهنمای ایجنت‌ها (AGENTS.md)](AGENTS.md)**: قراردادها، دستورهای ساخت/آزمون و قاعده‌های نگهداری برای تغییرات بعدی.
- 🧾 **[گزارش انتشار 2.5.2](RELEASE_2_5_2.fa.md)** و **[راهنمای نصب 2.5.2](INSTALL_2_5_2.fa.md)**: جزئیات اصلاحات، هش APKها و مراحل ارتقا (انتشار عمومی جاری GitHub).
- 📦 **[گزارش انتشار 2.5.1](RELEASE_2_5_1.fa.md)** و **[نصب 2.5.1](INSTALL_2_5_1.fa.md)**؛ **[گزارش انتشار 2.5](RELEASE_2_5.fa.md)** و **[نصب 2.5](INSTALL_2_5.fa.md)**: تحویل‌های محلی قبلی (تاریخی).
- 🎯 **[قرارداد فعال‌سازی و ثبت‌نام (ACTIVATION_ENROLLMENT.md)](ACTIVATION_ENROLLMENT.md)** و **[گزارش راستی‌آزمایی رله ناوگان (FLEET_RELAY_VERIFICATION_2026-12-08.fa.md)](FLEET_RELAY_VERIFICATION_2026-12-08.fa.md)**: رفتار فعال‌سازی خودکار/دستی، اثبات `BPA1`، نصب خصوصی هاب و شواهد آزمون.
- 🔍 **[بررسی عمیق OTP (OTP_RECEIVE_SEND_AUDIT_2026-12-06.fa.md)](OTP_RECEIVE_SEND_AUDIT_2026-12-06.fa.md)**: audit تاریخ‌دار مسیر OTP و وضعیت به‌روز اصلاحات.
- 🏷️ **[انتشار و نصب 2.1.15](RELEASE_2_1_15.fa.md)** / **[نصب 2.1.15](INSTALL_2_1_15.fa.md)**: انتشار عمومی پیشین GitHub و فایل‌های تاریخی `releases/v2.1.15/`.
- 🗂️ **[راهنمای نصب 2.1.8](INSTALL_2_1_8.fa.md)**، **[گزارش 2.1.9](RELEASE_2_1_9.fa.md)**، **[نصب 2.1.9](INSTALL_2_1_9.fa.md)** و **[گزارش 2.1.8](RELEASE_2_1_8.fa.md)**: snapshotهای تاریخ‌دار.
- 📜 **[تاریخچه تغییرات (CHANGELOG.md)](CHANGELOG.md)**: خلاصهٔ همهٔ نسخه‌ها.
- 📄 **[مجوز پروژه (LICENSE)](LICENSE)**: MIT.

---

## 📄 مجوز انتشار (License)

این پروژه تحت مجوز **MIT License** منتشر شده است.
