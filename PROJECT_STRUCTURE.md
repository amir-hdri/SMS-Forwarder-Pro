# Project Directory Structure: Forward BarPro (Android Client & Backend)
# ساختار جامع دایرکتوری و معماری پروژه Forward BarPro

این سند ساختار واقعی فایل‌ها، ماژول‌ها و وظایف بخش‌های مختلف پروژه **Forward BarPro** را در نسخهٔ **2.5.2 (کد 21)** تشریح می‌کند. پوشه‌های تولیدی/ابزار محلی (`build/`، `.gradle/`، `.idea/`، `.kotlin/`، `.pytest_cache/`، `__pycache__/`، `graphify-out/`) در نمای زیر نیامده‌اند.

---

```
SMS-Forwarder-Pro/
│
├── .github/workflows/ci.yml                  # CI: JDK 21؛ testDriverDebugUnitTest، testHubDebugUnitTest، lintDriverDebug، lintHubDebug
├── .context/STATE.md                         # وضعیت جاری انتشار/تغییرات (پیش از کارهای بعدی بخوانید)
├── .env.example                              # نمونهٔ متغیر محیطی قدیمی (GEMINI_API_KEY)
├── .gitignore
│
├── README.md                                 # معرفی، نسخهٔ جاری 2.5.2، ویژگی‌ها، قرارداد، مجوزها، دستورهای ساخت/آزمون
├── AGENTS.md                                 # راهنمای ایجنت‌ها: قراردادها، دستورها، قاعدهٔ انتشار و محدودیت‌ها
├── ARCHITECTURE.md                           # معماری فنی نسخهٔ 2.5.2: جریان داده، لایه‌ها، امنیت، آزمون‌ها
├── API_DOCUMENTATION.md                      # قرارداد کامل HTTP بک‌اند محلی: مسیرها، هدرها، replay، OTP، خطاها
├── USER_GUIDE.md                             # راهنمای کاربری راننده و هاب، فعال‌سازی، مجوزها، عیب‌یابی
├── PRIVACY_POLICY.md                         # سیاست حریم خصوصی، ماسک‌گذاری، TTL و مرزهای داده
├── PROJECT_STRUCTURE.md                      # همین سند
├── CHANGELOG.md                              # تاریخچهٔ نسخه‌ها از 2.1.3 تا 2.5.2
├── LICENSE                                   # MIT License
├── metadata.json                             # متادیتای قدیمی پروژه (نام/توضیح)
│
├── ACTIVATION_ENROLLMENT.md                  # قرارداد فعلی فعال‌سازی/ثبت‌نام و snapshotهای تاریخی
├── AUTOMATIC_ACTIVATION.md                   # snapshot تاریخ‌دار نامزد 2.1.4 (جایگزین‌شده)
├── HUB_CREDENTIAL_VERIFICATION.md            # snapshot تاریخ‌دار 2026-11-02 (اعتبارنامهٔ هاب)
├── OTP_RECEIVE_SEND_AUDIT_2026-12-06.fa.md    # audit تاریخ‌دار مسیر OTP و وضعیت اصلاحات
├── FLEET_RELAY_VERIFICATION_2026-12-08.fa.md  # گزارش تاریخ‌دار آزمون رله/ناوگان 2026-12-08
│
├── RELEASE_2_5_2.fa.md                       # گزارش انتشار عمومی 2.5.2 (جاری) + هش APKها
├── INSTALL_2_5_2.fa.md                       # راهنمای نصب 2.5.2 (جاری)
├── RELEASE_2_5_1.fa.md / INSTALL_2_5_1.fa.md # تحویل محلی 2.5.1 (تاریخی)
├── RELEASE_2_5.fa.md / INSTALL_2_5.fa.md     # تحویل محلی 2.5 (تاریخی)
├── RELEASE_2_1_15.fa.md / INSTALL_2_1_15.fa.md # انتشار عمومی پیشین GitHub v2.1.15 (تاریخی)
├── RELEASE_2_1_8.fa.md / INSTALL_2_1_8.fa.md # انتشار عمومی 2.1.8 (تاریخی)
├── RELEASE_2_1_9.fa.md / INSTALL_2_1_9.fa.md # انتشار عمومی 2.1.9 (تاریخی)
├── RELEASE_2_1_4.md / RELEASE_2_1_5.md / RELEASE_2_1_6.md # گزارش‌های عمومی قدیمی
├── BarPro_Forwarder_Compatibility_Audit.xlsx  # snapshot ممیزی اکتبر 2026 (v2.4)؛ اعداد آزمون/Otp قدیمی است
│
├── settings.gradle.kts                       # نام پروژه و مخازن Gradle
├── build.gradle.kts                          # اسکریپت ریشه
├── gradlew / gradlew.bat                     # Gradle Wrapper (نسخهٔ 9.3.1)
├── gradle.properties                         # نسخهٔ 2.5.2 / کد 21؛ endpoint مرکزی HTTP؛ شماره‌های هاب؛ کلید عمومی کانال امضا
├── local.properties                          # مسیر Android SDK (فایل محلی، معمولاً untracked)
├── gradle/
│   ├── libs.versions.toml                    # AGP 9.1.1، Kotlin 2.2.10، Compose BOM، Room، WorkManager، OkHttp، Robolectric، Roborazzi
│   └── wrapper/
│       ├── gradle-wrapper.jar
│       └── gradle-wrapper.properties         # distributionUrl: gradle-9.3.1-bin.zip
│
├── tools/
│   ├── barpro-sign.sh                        # keygen/pubkey/sign/verify اسناد ECDSA-P256 کانال‌های config/update
│   └── verify-private-hub-assets.py          # کنترل تولید/پاک‌سازی asset خصوصی هاب در بیلدهای عمومی/خصوصی
│
├── releases/
│   ├── v2.5.2/                               # انتشار عمومی جاری GitHub (دارایی‌های APK/متادیتا)
│   │   ├── Forward-BarPro-Driver-2.5.2.apk
│   │   ├── Forward-BarPro-Hub-2.5.2.apk
│   │   ├── INSTALL.fa.md
│   │   ├── SHA256SUMS
│   │   ├── SOURCE_INPUTS.json                # 216 ورودی ثابت سورس کامیت 89f8cb2
│   │   └── VERIFICATION.json                 # آزمون‌ها/lint/APKهای همان انتشار
│   └── v2.1.15/                              # انتشار عمومی پیشین (تاریخی)؛ tag روی ae2fbfa
│       ├── barpro-driver.config.signed
│       ├── barpro-driver.update.signed
│       ├── barpro-hub.config.signed
│       ├── barpro-hub.update.signed
│       ├── INSTALL.fa.md
│       ├── SHA256SUMS
│       ├── SOURCE_INPUTS.json                # 212 ورودی ثابت سورس کامیت ae2fb...
│       └── VERIFICATION.json                 # آزمون‌ها/lint/APKهای همان انتشار
│
├── app/
│   ├── build.gradle.kts                      # دو فلور driver/hub، امضای Release، BuildConfig، تسک توزیع APK و تولید asset خصوصی هاب
│   ├── proguard-rules.pro                    # قواعد R8/ProGuard (از جمله نگه‌داشت سازنده‌های WorkManager)
│   ├── .gitignore
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml           # مجوزها، SmsReceiver، BootReceiver، سرویس فورگراند، Notification Listener، PackageInstaller
│       │   ├── java/com/example/
│       │   │   ├── MainActivity.kt           # ناوبری Compose، انتخاب صفحه بر اساس APP_ROLE، دیالوگ‌ها
│       │   │   ├── SmsForwarderApp.kt         # Application، کانال‌های اعلان، راه‌اندازی اولیه
│       │   │   ├── crypto/
│       │   │   │   ├── AesEncryptionUtils.kt # AES-256-GCM، PBKDF2 با cache
│       │   │   │   ├── CryptoEngine.kt
│       │   │   │   └── SecureStorageManager.kt # EncryptedSharedPreferences/Keystore، بازیابی/ذخیرهٔ رکوردها
│       │   │   ├── data/
│       │   │   │   ├── local/
│       │   │   │   │   ├── AppDatabase.kt   # Room version 11 + مهاجرت‌های 6→11
│       │   │   │   │   ├── FilterRuleDao.kt
│       │   │   │   │   ├── ForwardConfigDao.kt
│       │   │   │   │   └── ForwardLogDao.kt
│       │   │   │   ├── model/
│       │   │   │   │   ├── FilterRule.kt
│       │   │   │   │   ├── ForwardConfig.kt # پیش‌فرض endpoint HTTP مرکزی، timeout 15s، maxRetries 2، health interval 5m
│       │   │   │   │   └── ForwardLog.kt    # وضعیت‌ها SUCCESS/FAILED/SKIPPED/PENDING/SMS_DISPATCHED/SMS_SENT/SMS_DELIVERED
│       │   │   │   └── repository/
│       │   │   │       └── SmsForwardRepository.kt # دریافت، outbox Room، HTTP/GSM، heartbeat gate، lock، رمزنگاری، probe polling 25×3s/75s
│       │   │   ├── enrollment/
│       │   │   │   ├── BootstrapClient.kt    # challenge/prove/poll/hub-enroll، Retry-After، علت 403
│       │   │   │   ├── BootstrapCoordinator.kt # چالش ماندگار، poll 60 باره، چرخش سیم 20s
│       │   │   │   ├── BootstrapSms.kt / BootstrapSmsDispatch.kt # BPA1#nonce، انتخاب سیم، 90s، MAX_ATTEMPTS=5
│       │   │   │   ├── DeviceBootstrapKey.kt # RSA 2048 در AndroidKeyStore، AES-GCM، deviceId هاب
│       │   │   │   ├── DriverActivationRuntime.kt / DriverActivationStage.kt # صاحب فعال‌سازی، مراحل/retry
│       │   │   │   ├── DriverBootstrapWorker.kt # KEEP برای بازیابی، REPLACE برای بازتلاش صریح
│       │   │   │   ├── EnrollmentClient.kt / EnrollmentManager.kt / EnrollmentContract.kt
│       │   │   │   ├── EnrollmentIntentRouter.kt
│       │   │   │   ├── HubBootstrapWorker.kt # اثبات inline، debounce، initialDelay=5s، KEEP
│       │   │   │   ├── HubInstallContract.kt / HubInstallManager.kt / HubInstallRuntime.kt / HubInstallWorker.kt
│       │   │   ├── network/
│       │   │   │   ├── BarProContract.kt     # مسیرها، هدرها، TTL 300s، skew 30s، configurationError
│       │   │   │   ├── CellularEgress.kt     # انتخاب شبکهٔ NOT_VPN هنگام VPN
│       │   │   │   ├── DeviceStatusHelper.kt
│       │   │   │   ├── HubRequestAuth.kt     # امضای RSA درخواست‌های HUB1_
│       │   │   │   ├── ManagedTransport.kt   # فقط HTTP 87.107.160.251:80؛ HTTPS دیگران
│       │   │   │   ├── ServerClock.kt         # کالیبراسیون از هدر Date در SharedPreferences
│       │   │   │   ├── ServerHealthMonitor.kt # ping سلامت، interval 1..60، debounce خطای 30s، restartIfActive، هشدار/بازیابی
│       │   │   │   └── SmsForwarderClient.kt # payload، headers، duplicate، health، receipt، relay، پیام متمایز 502/504
│       │   │   ├── otp/OtpExtractor.kt       # کد 5 رقمی برچسب‌دار + قالب 6 رقمی؛ 4/7 رد؛ gate فرستنده
│       │   │   ├── receiver/
│       │   │   │   ├── BootReceiver.kt       # BOOT_COMPLETED/QUICKBOOT/MY_PACKAGE_REPLACED
│       │   │   │   └── SmsReceiver.kt        # BROADCAST_SMS، WakeLock 10s/15s، BPA1 inline، اعلان
│       │   │   ├── service/
│       │   │   │   ├── CleanupWorker.kt
│       │   │   │   ├── HeartbeatAlarmManager.kt
│       │   │   │   ├── HeartbeatAlarmReceiver.kt # WakeLock 25s
│       │   │   │   ├── MaintenanceWorker.kt
│       │   │   │   ├── PermissionNotifier.kt
│       │   │   │   ├── ServerHealthNotifier.kt
│       │   │   │   ├── SmsForwarderService.kt # foregroundServiceType remoteMessaging|dataSync، restartIfActive=false
│       │   │   │   ├── SmsNotificationListener.kt # رکورد SKIPPED، بدون مدرک سیم‌کارت
│       │   │   │   ├── SmsResultReceiver.kt
│       │   │   │   └── SmsSyncWorker.kt      # KEEP، تأخیر 0..45s، MAX_RETRIES=5
│       │   │   ├── ui/
│       │   │   │   ├── components/StatusBadge.kt
│       │   │   │   ├── screens/              # DashboardScreen, LogsScreen, ManagedDriverScreen, OtpInquiryDialog, PermissionDialog,
│       │   │   │   │                         # PermissionManagerScreen, RulesScreen, ServerConfigScreen, ServerGuideSheet, TestSmsDialog,
│       │   │   │   │                         # BackgroundExecutionGuideSheet
│       │   │   │   ├── theme/Color.kt, Theme.kt, Type.kt
│       │   │   │   └── viewmodel/MainViewModel.kt
│       │   │   ├── update/
│       │   │   │   ├── AppUpdateManager.kt / InstallResultReceiver.kt / UpdateNotifier.kt / UpdateManifest.kt
│       │   │   │   ├── RemoteConfig.kt / RemoteConfigClient.kt / SignedPayload.kt / UpdateStore.kt
│       │   │   └── utils/
│       │   │       ├── CarrierDetector.kt / CarrierRoutingTable.kt
│       │   │       ├── DriverSmsSubscription.kt
│       │   │       ├── KeyedMutex.kt / LogSanitizer.kt / PermissionHelper.kt / SecurityUtils.kt / SignatureUtils.kt
│       │   │       ├── SmsDispatch.kt / SmsFallbackEnvelope.kt / SmsParser.kt / SmsRelayHelper.kt
│       │   └── res/
│       │       ├── drawable/                  # ic_barpro_logo.xml, ic_barpro_full_logo.xml, ic_launcher_foreground.xml, ic_launcher_background.xml
│       │       ├── mipmap-anydpi-v26/           # ic_launcher.xml, ic_launcher_round.xml
│       │       ├── values/                     # strings.xml (app_name=Forward BarPro), colors.xml, themes.xml, font_certs.xml
│       │       ├── values-fa/strings.xml
│       │       └── xml/                        # backup_rules.xml, data_extraction_rules.xml, network_security_config.xml
│       ├── driver/assets/
│       │   ├── barpro-offline-config.signed
│       │   └── barpro-offline-update.signed
│       ├── hub/assets/
│       │   ├── barpro-offline-config.signed
│       │   └── barpro-offline-update.signed
│       ├── debug/res/xml/network_security_config.xml # cleartext برای 87.107.160.251، localhost، 127.0.0.1، ::1 + CA سرور
│       ├── test/                              # آزمون‌های JVM مشترک (Robolectric/Roborazzi)
│       │   ├── java/com/example/              # 50+ کلاس آزمون مشترک از جمله BarProContractTest, SmsParserTest, DriverForwardingStrategyTest,
│       │   │                                   # BootstrapCoordinatorTest, Phase1ActivationTest, BootstrapActivationSimTest, DriverHeartbeatAndProbeReliabilityTest, ... (شمارش فعلی از خروجی آزمون)
│       │   └── resources/                     # bootstrap-server-grant*.json، hub-owned-loopback.p12، maintenance-overlay-*.signed، schema-v8/9.sql، screenshots/
│       ├── testDriver/java/com/example/        # 8 کلاس آزمون مخصوص راننده (DriverActivationStageTest, DriverActivationViewModelTest, ...)
│       ├── testHub/java/com/example/           # 7 کلاس آزمون مخصوص هاب (HubDirectForwardTest, HubBootstrapWorkerTest, PrivateHubRelayTest, ...)
│       └── androidTest/java/com/example/       # 8 کلاس Instrumentation: DeployedForwarderE2ETest، EnrollmentIntentE2ETest،
│                                               # NativeBootstrapCryptoTest، NativeRelaySafetyTest، NativeUpgradePolicyTest،
│                                               # Phase25DriverReadinessE2ETest، ServerConfigE2ETest، ExampleInstrumentedTest
│
└── backend/                                  # بک‌اند محلی FastAPI + Redis Vault/Streams + اتوماسیون (جایگزین BarPro-main نیست)
    ├── app/
    │   ├── main.py                           # FastAPI، SecurityHeadersMiddleware، مدیریت خطا (429/HTTP/422)، GET /health
    │   ├── api/v1/__init__.py                # mount روتر rpa زیر /api/v1/otp و /api/v1/rpa
    │   ├── api/v1/endpoints/rpa.py            # /sms-forwarder (+ الیاس‌ها/شماره‌دار)، replay، 64KB، HEALTH_CHECK، /sms-gateway، RpaWebhookHandler
    │   ├── schemas/rpa.py                     # OTP_LENGTHS=(5,6), is_valid_otp()، SmsForwarderRequest/CanonicalResponse/ErrorResponse، WaybillStatus/Outcome
    │   ├── services/otp_vault.py              # نرمال‌سازی ارقام/شماره، استخراج OTP، امضای BP1، idempotency، ولت/stream/pubsub، sms_received_at
    │   ├── core/config.py                     # SMS_FORWARDER_SECRET، TTL 180s، wait 90s، idempotency 120s، lock 120s، REDIS_URL، ENVIRONMENT
    │   ├── core/redis.py                      # RedisManager حافظه‌ای: vault/channel/idempotency/correlation/lock keys، stream، wait_for_otp
    │   ├── core/limiter.py                    # محدودیت 60/min بر اساس X-Driver-Id یا IP (slowapi یا fallback حافظه‌ای)
    │   ├── core/logging.py                    # safe_log_otp_event، mask_phone (4+***+4)، redact secret/token/body
    │   ├── automation/waybill_enhanced.py     # EnhancedWaybillManager، انتقال وضعیت، تزریق OTP در صفحه، مصرف اتمیک OTP
    │   └── workers/
    │       ├── arq_worker.py                   # worker پردازش stream با قفل راننده (mock page در نبود وابستگی)
    │       └── waybill_worker.py               # worker تکمیل/صدور بارنامه
    └── tests/                                  # 5 فایل، 131 تابع آزمون (روی این مک به دلیل نبود fastapi/pydantic اجرا نمی‌شود)
        ├── test_foundational_otp.py
        ├── test_inbound_sms_relay_and_shortcodes.py
        ├── test_otp_pipeline.py
        ├── test_sms_forwarder_api.py
        └── test_staff_verification.py
```

## یادداشت‌های ساختار

- **دو فلور فقط در امضای Gradle/دارایی‌ها تفاوت دارند**؛ سورس مشترک `app/src/main` است. تنها پوشه‌های مخصوص فلور `app/src/driver/assets` و `app/src/hub/assets` و پوشه‌های آزمون `testDriver`/`testHub` هستند.
- **APKهای توزیع‌شده** توسط تسک `copy< Variant >DistributionApk` در `app/build.gradle.kts` در `app/build/outputs/distribution/` ساخته می‌شوند؛ نام‌ها `Forward-BarPro-Driver-<variant>.apk` و `Forward-BarPro-Hub-<variant>.apk` هستند. فایل‌های انتشار عمومی 2.5.2 در `releases/v2.5.2/` و دارایی GitHub Release هستند؛ تحویل محلی 2.5.1 در پوشهٔ `app/build/outputs/distribution/Forward-BarPro-2.5.1/` تاریخی است.
- **بیلد خصوصی هاب** فقط با فایل پروفایل بیرونی و `--no-build-cache` asset `assets/barpro_hub_install.json` را تولید می‌کند؛ بیلدهای عمومی هیچ asset خصوصی ندارند.
- **آمار snapshot ۲۰۲۶-۱۲-۲۵:** Driver ۴۵۴ آزمون (۴۵۲ پاس، ۲ skip)، Hub ۳۸۶ آزمون (۳۷۵ پاس، ۱۱ skip)، جمع ۸۴۰ مورد (۸۲۷ پاس، ۱۳ skip، ۰ خطا)؛ Lint دیباگ ۰ خطا (۹۸/۹۹ هشدار). تعداد آزمون‌ها را از خروجی همان اجرا گزارش کنید.
