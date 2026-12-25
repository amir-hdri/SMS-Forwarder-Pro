# Forward BarPro - معماری فنی سیستم (Technical Architecture)

این سند معماری فنی نسخهٔ **2.5.2 (کد 21)** را بر اساس سورس همین مخزن (`89f8cb2`) تشریح می‌کند. سامانه از دو بخش اصلی تشکیل شده است:

۱. **کلاینت اندروید (Forward BarPro)**: در دو فلور `driver` و `hub` از سورس مشترک `app/src/main` ساخته می‌شود؛ دریافت پیامک، استخراج OTP، ارسال HTTP به سرور مرکزی، رله/فالبک پیامکی به هاب، فعال‌سازی و صف آفلاین.
۲. **بک‌اند پردازش و اتوماسیون (FastAPI + Redis Vault/Streams + Playwright page contract)**: وب‌هوک دریافت پیامک، صندوق امن رمز یکبار مصرف (OTP)، صف پایدار و قرارداد اتوماسیون UTCMS. این بک‌اندِ مخزن، **جایگزین سرور تولیدی `BarPro-main` نیست**؛ مسیرهای `bootstrap/*` و `hub-enroll` و صدور بارنامه در `BarPro-main` پیاده‌سازی شده‌اند.

---

## ۱. دیاگرام کلان جریان داده سرتاسری (End-to-End System Flow)

```
[درگاه پیامک UTCMS / راهداری / سامانه سوخت]
           │
           │ پیامک کد تایید ۵ یا ۶ رقمی بارنامه / سهمیه سوخت
           ▼
┌────────────────────────────────────────────────────────────────────────┐
│              گوشی راننده یا هاب (Forward BarPro 2.5.2)                 │
│                                                                        │
│   SmsReceiver (BROADCAST_SMS, priority 999)                             │
│   ├─ پیام BPA1#<nonce> و نقش HUB → اثبات inline و کار یکتای KEEP (۵s)   │
│   ├─ پیامک عادی → WakeLock ۱۰ ثانیه → SmsForwardRepository            │
│   └─ SmsNotificationListener (اختیاری) → رکورد SKIPPED، نه مدرک سیم‌کارت │
│                                   ▼                                    │
│   SmsParser / OtpExtractor (فقط ۵ یا ۶ رقمی؛ ۴/۷/غیررقمی رد)          │
│                                   ▼                                    │
│   Room Outbox (schema 11) + حذف تکراری با fingerprint SHA-256          │
│                                   ▼                                    │
│   نقش DRIVER: HTTP اولویت‌دار → 429 بدون fallback → GSM BP1 در صورت خطا  │
│   نقش HUB: رله BP1 به /sms-gateway + ارسال مستقیم OTP به /sms-forwarder │
└──────────────────┬───────────────────────────────┬─────────────────────┘
                   │ HTTP (پورت ۸۰ مرکزی)          │ GSM BP1#... (بدون اینترنت)
                   ▼                               ▼
┌──────────────────────────────────┐   ┌──────────────────────────────────┐
│ سرور مرکزی/محلی: /api/v1/otp/... │   │ هاب ۲ سیم‌کارته (نقش HUB)          │
│ FastAPI: auth, replay, OTP, vault│◄──┤ verify HMAC → Room outbox → HTTP │
│ Redis Vault + Stream + Pub/Sub   │   │ /api/v1/otp/sms-gateway          │
└──────────────────┬───────────────┘   └──────────────────────────────────┘
                   ▼
┌────────────────────────────────────────────────────────────────────────┐
│   RPA / اتوماسیون بارنامه (waybill_enhanced.py، Playwright page contract)│
│   wait_for_otp → مصرف اتمیک کد → تزریق در صفحه → تأیید صدور بارنامه     │
└────────────────────────────────────────────────────────────────────────┘
```

---

## ۲. لایه‌بندی کلاینت اندروید (Android Client Architecture)

### ۲.۱ رابط کاربری (Jetpack Compose / Material 3)
- **`MainActivity.kt`**: انتخاب صفحه بر اساس `BuildConfig.APP_ROLE`؛ برای `DRIVER` صفحهٔ `ManagedDriverScreen` و برای `HUB` کارت پایانهٔ هاب در `ServerConfigScreen`؛ داشبورد، لاگ‌ها، مجوزها و دیالوگ‌ها.
- **`DashboardScreen.kt`**: سوییچ اصلی با متن «سامانه آنلاین و فعال»/«سامانه غیرفعال»، ۳ شمارنده (`کل کدهای دریافتی`، `ارسال موفق به سرور`، `صف معوقه آفلاین`)، چک‌لیست مجوزها و پیام «تمامی مجوزهای سامانه تایید شده‌اند»، و دکمه‌های استعلام/تست/همگام‌سازی.
- **`PermissionManagerScreen.kt` / `PermissionHelper.kt`**: فهرست پویا از `PermissionItemInfo`؛ مجوزهای الزامی/اختیاری، وضعیت تیک سبز و راهنمای دسترسی.
- **`PermissionNotifier.kt`**: کانال `barpro_permission_channel` با `IMPORTANCE_HIGH` و اعلان «نیازمند تایید دسترسی سامانه بارپرو» هنگام لغو مجوز.
- **`ManagedDriverScreen.kt`**: فعال‌سازی خودکار سیم‌کارت (بدون تایپ شماره)، ورود دستی شماره/نام («استعلام و فعال‌سازی شماره راننده»)، مراحل `DriverActivationStage` و بازیابی.
- **`ServerConfigScreen.kt`**: برای نقش `DRIVER` به `ManagedDriverScreen` واگذار می‌کند؛ برای `HUB` کارت «مشخصات پایانه هاب ناوگان»، شماره‌های دو سیم‌کارت، توکن `HUB1_...` و تنظیمات اعلان/باتری را نشان می‌دهد.
- **`Color.kt` / `Theme.kt` / `strings.xml`**: پالت Slate-950 (`#030712`), Slate-900 (`#0F172A`), Cyan-500 (`#06B6D4`), Emerald-500، Rose-500؛ نام برنامه **Forward BarPro**.

### ۲.۲ مدل داده و ذخیره‌سازی (Room + Keystore)
- **`AppDatabase.kt`**: `version = 11` و مهاجرت‌های `6→7`, `7→8`, `8→9`, `9→10`, `10→11`؛ جدول‌های `app_config`، `forward_logs` و `filter_rules`.
- **`ForwardConfig`**: پیش‌فرض‌ها: `endpointUrl = http://87.107.160.251/api/v1/otp/sms-forwarder`، `timeoutSeconds = 15`، `maxRetries = 2`، `healthCheckIntervalMinutes = 5`، `healthFailureThreshold = 2`، `enableSmsFallback = false`، `primarySmsRelayEnabled = true`، شماره‌های هاب پیش‌فرض `09966567754` / `09047119812`، `isEncryptionEnabled = false`، `authType = CUSTOM_HEADER` با هدر `X-OTP-Webhook-Token`.
- **`ForwardLog`**: وضعیت‌های `SUCCESS`، `FAILED`، `SKIPPED`، `PENDING`، `SMS_DISPATCHED`، `SMS_SENT`، `SMS_DELIVERED`؛ `smsType` شامل `UTCMS_OTP`، `UTCMS_CONFIRMATION`، `UTCMS_WARNING`، `OTHER`؛ متن/OTP/شماره ذخیره‌شده ماسک می‌شوند.
- **`SecureStorageManager` / `AesEncryptionUtils` / `CryptoEngine`**: نگهداری کلیدها/جفت‌ها و اعتبارنامه‌ها در `AndroidKeyStore` و `EncryptedSharedPreferences`؛ ستون‌های حساس در Room خالی/redacted هستند. `AesEncryptionUtils` کلید PBKDF2 را cache می‌کند.

### ۲.۳ لایه شبکه و قرارداد (`BarProContract` / `ManagedTransport`)
- **`BarProContract`**: ثابت‌های `PATH = /api/v1/otp/sms-forwarder`، `WEBHOOK_ALIAS_PATH = /api/v1/otp/webhook`، `GATEWAY_PATH = /api/v1/otp/sms-gateway`، `TOKEN_HEADER = X-OTP-Webhook-Token`، `DRIVER_PHONE_HEADER = X-Driver-Phone`، `DEVICE_ID_HEADER = X-Device-Id`، `OTP_TTL_MS = 300_000` و `MAX_CLOCK_SKEW_MS = 30_000`.
- **`configurationError(config, requireRecipient)`**: آدرس کامل HTTP/HTTPS می‌خواهد؛ برای میزبان مرکزی فقط HTTP پورت ۸۰ مجاز است؛ cleartext برای دیگر میزبان‌ها فقط با `allowCleartextTransport`؛ نام کاربری/رمز/فرگمنت ممنوع؛ مسیر باید `sms-forwarder`، `webhook`، `sms-gateway` یا نسخهٔ شماره‌دار آن باشد؛ توکن نمی‌تواند URL باشد؛ رمزنگاری بدنه باید خاموش باشد (`isEncryptionEnabled=false`)؛ در صورت `requireRecipient` شمارهٔ ۱۱ رقمی ایران معتبر است؛ و `retryable` فقط `null`، `408`، `429` و `5xx` را بازتلاش‌پذیر می‌داند.
- **`ManagedTransport`**: `CENTRAL_HOST = 87.107.160.251`؛ `canonical` آدرس `https://87.107.160.251:443` را به `http://...:80` نگاشت می‌کند؛ `permitsForwarderTransport` برای میزبان مرکزی فقط HTTP 80 و برای بقیه HTTPS را می‌پذیرد؛ `network_security_config.xml` فقط برای همین میزبان cleartext را باز می‌کند (localhost/127.0.0.1/::1 فقط در debug).
- **`ServerClock`**: از هدر `Date` پاسخ سرور استفاده می‌کند؛ اختلاف کمتر از ۱۵ ثانیه را صفر و از ۳۰ ثانیه را اعمال می‌کند (سقف ۲۴ ساعت)؛ مقدار را در `SharedPreferences` (`barpro_server_clock`) ذخیره می‌کند؛ زمان مبدأ پیامک هرگز جایگزین نمی‌شود.
- **`SmsForwarderClient`**: ارسال JSON با `X-OTP-Webhook-Token`، `User-Agent: BarPro-Forwarder-Android/1.0` و در صورت وجود `X-Driver-Phone` و `X-Device-Id`؛ آدرس راننده با توکن ۶۴ رقمی هگز به `/sms-forwarder/<phone>` تبدیل می‌شود؛ `followRedirects=false`، `retryOnConnectionFailure=false`؛ `maxRetries` پیش‌فرض ۲ (بیشینه ۳)؛ پاسخ موفق فقط با `success=true`، `status` مورد انتظار (یا `duplicate` وقتی `success` انتظار می‌رود) و در حالت OTP با `otp_detected=true`؛ `HEALTH_CHECK` پاسخ `ready` را می‌خواهد؛ `OTP_RECEIPT_STATUS`/`SMS_PROBE_STATUS` برای رسید خواندنی است؛ پیام‌های `502`/`504` متمایز و سایر `5xx` شامل کد HTTP هستند؛ `relayGatewaySms` پاکت BP1 را به `/sms-gateway` می‌فرستد. تست پیامک راننده (`testDriverSmsRoute`) تا ۲۵ بار با فاصلهٔ ۳ ثانیه (سقف ۷۵ ثانیه) poll می‌کند و در خطای شبکه/`5xx` گذرا ادامه می‌دهد.
- **`HubRequestAuth`**: برای توکن `HUB1_<16hex>_<64hex>` هر درخواست را با `X-OTP-Webhook-Token`، `X-OTP-Hub-Device` (`hub_<32hex>`)، `X-OTP-Hub-Timestamp` (ثانیه از `ServerClock.calibratedNow(context)`)، `X-OTP-Hub-Nonce` (۱۶ بایت تصادفی URL-safe Base64) و `X-OTP-Hub-Signature` (امضای RSA روی `barpro-hub-request-v1\n<device>\n<METHOD>\n<path>\n<timestamp>\n<nonce>\n<SHA256(body)>`) امضا می‌کند. فقط `POST` هم‌مبدأ بدون query روی `/api/v1/otp/(sms-forwarder|sms-gateway)(/<phone>)?` و `/api/v1/otp/bootstrap/prove` مجاز است.
- **`ServerHealthMonitor`**: `performHealthPing` فقط با `isMasterEnabled`، `userConsentGiven`، آدرس غیرخالی و نبود `blockedByMandatoryUpdate`؛ نقش DRIVER هنگام فعال بودن VPN از `CellularEgress` استفاده می‌کند؛ `healthCheckIntervalMinutes` در بازهٔ `1..60` است؛ `DriverHeartbeatGate` فقط موفقیت را در پنجرهٔ ۳۰ ثانیه‌ای ثبت می‌کند و پس از فعال‌سازی `performHeartbeatWithImmediateRetry` تا ۳ تلاش با تأخیر ۲ و ۵ ثانیه انجام می‌دهد (`CancellationException` عبور می‌کند). وضعیت با `stateLock`/`periodicLock` سریال می‌شود؛ خطاهای سریع پشت‌سرهم یک پروفایل در پنجرهٔ ۳۰ ثانیه‌ای (`FAILURE_DEBOUNCE_WINDOW_MS`) یک رخداد قطعی شمرده می‌شوند، هشدار فعال فقط یک‌بار نمایش داده می‌شود و `recordSuccess` شمارنده/پنجره را صفر می‌کند؛ `startPeriodicMonitoring` پارامتر `restartIfActive` دارد.

### ۲.۴ موتور استخراج OTP و پاکت‌ها
- **`OtpExtractor.kt`**: کد **۵ رقمی** فقط با برچسب/کلیدواژهٔ OTP (`کد تایید/کد ورود/رمز یکبار مصرف/...`) و کد **۶ رقمی** با قالب‌های قدیمی پشتیبانی می‌شود؛ ۴/۷/غیررقمی رد می‌شود؛ `رمز دوم` و پیامک‌های تأیید بدون کلیدواژهٔ OTP رد می‌شوند؛ دو حالت با/بدون gate فرستنده (برای DRIVER/HUB).
- **`SmsParser.kt`**: نرمال‌سازی ارقام فارسی/عربی و ZWNJ؛ whitelist سرشماره‌های UTCMS/BarPro/RMTO/ircars؛ فیلتر بانک/تبلیغات؛ پشتیبانی از `5000`/`9000` فقط با کلیدواژهٔ باربری؛ `isUtcmsSms`/`detectSmsType`/`extractOtp`/`extractTrackingCode`؛ `computeFingerprint` با SHA-256 برای حذف تکراری دو مسیر دریافت؛ overlay متنی/سرشماره از `RemoteConfig` (signed).
- **`SmsFallbackEnvelope.kt`**: `BP1#<phone>#<timestamp>#<code>#<signature>`؛ طول حداکثر ۱۶۰؛ `code` الگوی `[0-9]{4,8}|TEST|HEALTH_CHECK` (تولیدکننده‌های فعلی ۵/۶ رقمی یا TEST/HEALTH_CHECK می‌سازند؛ سرور ۵/۶ را می‌پذیرد)؛ امضای ۳۲ هگز از ۱۶ بایت نخست `HMAC-SHA256(secret, "BP1#phone#timestamp#code")`؛ `deriveDriverKey` = HMAC با `barpro-driver-v1:<phone>`؛ `verifyForHub` امضای سراسری قدیمی یا مشتق‌شده را می‌پذیرد؛ مقایسه با `MessageDigest.isEqual`.
- **`SmsRelayHelper.kt` / `SmsDispatch.kt`**: ارسال GSM با `PendingIntent` یکتای `(logId xor attemptAt)`؛ `MAX_ATTEMPTS = 5`؛ `RESULT_TIMEOUT_MS = 45_000`؛ `deliveryReport` وضعیت PDU (3gpp/3gpp2) را به `DELIVERED/PENDING/FAILED/UNCONFIRMED` نگاشت می‌کند؛ `bootstrap` فعال‌سازی از `SmsDispatch.bootstrapResultIntent` و `cancelBootstrapAttempt` استفاده می‌کند.
- **`CarrierDetector.kt` / `CarrierRoutingTable.kt`**: تشخیص اپراتور از پیش‌شماره/PLMN (`43211/43219` همراه اول، `43235` ایرانسل، `43220/43221` رایتل)؛ `resolveHubNumbers` پیش‌فرض بیلد را بر تنظیم اپراتور مقدم می‌داند؛ `resolveRoute` سیم هم‌اپراتور را primary و دیگری را failover می‌کند؛ تصحیح جابه‌جایی فیلدها؛ `sameCarrierGroup` گروه همراه اول/ایرانسل؛ `CarrierRoutingTable` با LPM (۴ و ۵ رقمی) و fallback به همراه اول؛ `DriverSmsSubscription` برچسب `SIM n (Sub #id)` را بدون خواندن رقم داخل `Sub #` تفسیر می‌کند و `slotNumber` فقط `SIM n` ابتدای برچسب را می‌خواند.

### ۲.۵ فعال‌سازی و ثبت‌نام (`enrollment/*`)
- **`BootstrapClient`**: مسیرهای `POST /api/v1/otp/bootstrap/{challenge,prove,poll}` و `POST /api/v1/otp/hub-enroll`؛ `Retry-After` را می‌خواند؛ `X-BarPro-Bootstrap-Reason` (۵ علت: `sim_origin_mismatch`، `no_active_registration`، `conflicting_tenant_identities`، `binding_conflict`، `registration_denied`) و `X-BarPro-Bootstrap-Denied-At` (ثانیهٔ epoch، نمایش `HH:mm`) را در پیام‌های `403` می‌آورد؛ پاسخ بیش از ۱۶KB رد می‌شود؛ `followRedirects=false`؛ `poolConnections` اختیاری.
- **`BootstrapCoordinator`**: چالش ماندگار در `SecureStorageManager`، یک تلاش کلید‌محور، `BootstrapSmsDispatch` برای مودم و callback، `repeat(60)` با `pause` پیش‌فرض ۳ ثانیه؛ `Retry-After` واقعی با کف ۵ و سقف ۹۰۰ ثانیه (`THROTTLE_RETRY_MS = 60s` fallback)؛ `sim_origin_mismatch` چرخش فوری با حداقل فاصلهٔ ۲۰ ثانیه و جدا بودن مقصد هاب از چرخش سیم (`destinations` و `subscriptionCount`)؛ ۳ خطای شبکهٔ پیاپی poll؛ `410` چالش را پاک می‌کند؛ `429` پنجره را ذخیره می‌کند.
- **`BootstrapSms` / `BootstrapSmsDispatch`**: پیام `BPA1#<nonce>` (nonce ۴۳ کاراکتر URL-safe)؛ `BootstrapSmsDispatch.PROOF_TIMEOUT_MS = 90_000`؛ انتخاب سیم بر اساس شمارهٔ خود سیم؛ اگر شماره‌ها خوانا و هیچ‌کدام مطابق نبود خطای صریح؛ در صورت ناخوانا بودن شماره، ترتیب ترجیح اپراتوری (`carrierPreferredOrder` با MCC/MNC) بدون انحصار؛ `MAX_ATTEMPTS = 5`؛ چرخش callback با حداقل ۳۰ ثانیه پس از خطا؛ `BootstrapSms` فقط Origin واقعی را از `originatingAddress` می‌گیرد و شماره را حدس نمی‌زند.
- **`DeviceBootstrapKey`**: RSA 2048 در `AndroidKeyStore` (alias `barpro-driver-bootstrap-rsa-v1`) با امضا PKCS1 SHA-256 و رمزگشایی OAEP؛ `publicKey` استاندارد Base64؛ `hubDeviceId = "hub_" + 32 hex SHA-256(DER public key)`؛ `binding(protocol, nonce, deviceId)`؛ رمزگشایی `wrapped_key` (۲۵۶ بایت RSA-OAEP SHA-256/MGF1-SHA1) → کلید ۳۲ بایتی AES-256-GCM (IV ۱۲ بایت، tag ۱۲۸ بیت، AAD همان binding).
- **`EnrollmentContract`**: `PROTOCOL = barpro-driver-v1`؛ `normalizedName` با NFKC، `ي/ى→ی`، `ك→ک`، `آ/أ/إ/ٱ→ا`، `ة→ه`، ZWNJ→فاصله، حذف اعراب و جمع فاصله‌ها؛ `requireNameMatch` برابری کامل؛ `parseCredentials` اعتبارسنجی پروتکل/شماره/توکن ۶۴ هگز/مسیر شماره‌دار/هم‌مبدأ/حداقل یک شمارهٔ هاب/نام؛ `trustedServer` و `parseLink` (لینک `barpro-forwarder://enroll#ticket=...&server=...` با ticket ۲۰ تا ۱۰۲۴ کاراکتر ASCII، مبدأ سرور هم‌ریشه، بدون query/فرگمنت)؛ `isEnrolledDriver`؛ `hubNumbers` (برای رانندهٔ ثبت‌شده مقدار ذخیره‌شده را مقدم می‌داند).
- **`EnrollmentClient` / `EnrollmentManager` / `EnrollmentIntentRouter`**: مصرف لینک یک‌بارمصرف/اعتبار ۱۵ دقیقه‌ای `/api/v1/otp/enroll`؛ اعتبارنامهٔ رمز‌شده تا زمان مجوزهای SMS در Keystore نگه داشته می‌شود؛ ذخیره در Room با ستون‌های redacted؛ نسل درخواست/مالکیت/توقف/رضایت؛ `DriverActivationRuntime` صاحب مشترک UI، پس‌زمینه و بازیابی است؛ `DriverBootstrapWorker` برای بازیابی `KEEP` و برای بازتلاش صریح کاربر `REPLACE`.
- **`HubInstallContract` / `HubInstallManager` / `HubInstallRuntime` / `HubInstallWorker`**: `HubInstallProfile` از `assets/barpro_hub_install.json` (`protocol=barpro-hub-install-v1`، `server`، `capability` ۴۳ کاراکتر، `expires_at` حداکثر ۲۴ ساعت)؛ `HubInstallCredentials` (`protocol=barpro-hub-v1`، `device_id`، `webhook_token` regex `HUB1_[0-9a-f]{16}_[0-9a-f]{64}`، `endpoint_url` دقیقاً `/api/v1/otp/sms-forwarder` هم‌مبدأ، `hub_phone_mci`/`hub_phone_irancell`)؛ `HubInstallWorker` با `KEEP`، شبکهٔ متصل، backoff خطی ۱۰ ثانیه و حداکثر ۶ تلاش؛ hash قابلیت مصرف‌شده از تكرار ثبوت جلوگیری می‌کند؛ ارتقای عمومی هاب پروفایل و grant ذخیره‌شده را حفظ می‌کند.
- **`BootstrapSms` در هاب (`HubBootstrapWorker` / `SmsReceiver`)**: `SmsReceiver` فقط در نقش HUB پیام `BPA1#...` را با `originatingAddress` یکسان در همهٔ بخش‌ها می‌پذیرد؛ `BootstrapProofDebounce` با کلید `origin\nmessage` و پنجرهٔ ۶۰ ثانیه پیش از `goAsync` از اثبات تکراری جلوگیری می‌کند؛ `proveDirect` فوراً در `SmsReceiver` (با مهلت ۱۰ ثانیه) اجرا می‌شود و در صورت `PROVED`/`PERMANENT_FAILURE` کار یکتای تأخیری را لغو می‌کند؛ کار یکتای `hub-bootstrap-<sha256(origin\nnonce)>` با `initialDelay = 5s` و `ExistingWorkPolicy.KEEP` و شبکهٔ متصل redeliveryها را ادغام می‌کند؛ `proveOnce` با `BootstrapClient.prove` و `BarProContract.token(config)` و در صورت VPN با `CellularEgress`؛ `401/403/410/422` خطای دائمی و بقیه بازتلاش‌پذیر.

### ۲.۶ به‌روزرسانی و کانال‌های امضاشده (`update/*`)
- **`SignedPayload`**: قالب `base64url(payload_json).base64url(ECDSA-P256-SHA256 signature)`؛ امضا روی بایت‌های ASCII بخش اول؛ کلید عمومی در `BARPRO_CONFIG_PUBLIC_KEY`.
- **`RemoteConfig` / `RemoteConfigClient`**: overlay امضاشده با `audience`/`schema`/`version`/`webhookToken`/`remoteKeywords`؛ `applyTo` توکن و هدر را با حفظ نوع احراز هویت به‌روز می‌کند؛ اسناد Driver نمی‌توانند `endpointUrl`/`webhookToken` را جایگزین کنند؛ `UpdateStore` نسخهٔ اعمال‌شده و payloadها را نگه می‌دارد؛ `MaintenanceWorker` با `configAccessLock` اتمیک وصله می‌کند.
- **`UpdateManifest` / `AppUpdateManager` / `UpdateNotifier` / `InstallResultReceiver`**: manifest امضاشده شامل `audience`، `version`، hash/اندازهٔ APK و `mandatory`؛ دانلود APK و `PackageInstaller` با `REQUEST_INSTALL_PACKAGES`؛ حفظ تصمیم توقف/رضایت/هویت در ارتقا؛ کانال‌های آفلاین امضاشده در `app/src/driver/assets/` و `app/src/hub/assets/` همراه APK هستند.
- **`HubProvisioningAssets` در `app/build.gradle.kts`**: برای بیلد خصوصی هاب، فایل پروفایل بیرون از مخزن (`BARPRO_HUB_PROVISIONING_PROFILE_FILE`) لازم است و `--no-build-cache` اجباری است؛ asset در هر بیلد پاک و بازتولید می‌شود؛ بیلدهای عمومی هیچ asset خصوصی ندارند و `BARPRO_DRIVER_WEBHOOK_TOKEN`/`BARPRO_HUB_WEBHOOK_TOKEN` باید خالی باشند.

### ۲.۷ پس‌زمینه و تاب‌آوری (`service/*`، `receiver/*`)
- **`SmsForwarderService`**: سرویس فورگراند با `foregroundServiceType="remoteMessaging|dataSync"`، اعلان کانال `sms_forwarder_service` با `IMPORTANCE_LOW`، `START_STICKY` و توقف در `stopService`؛ پایش دوره‌ای با `restartIfActive = false` شروع می‌شود تا `startService`های مکرر حلقه/Heartbeat را تکرار نکنند.
- **`SmsReceiver`**: مجوز `BROADCAST_SMS`، اولویت ۹۹۹؛ `WakeLock` ۱۰ ثانیه برای پردازش پیامک، ۱۵ ثانیه برای اثبات فعال‌سازی، `goAsync` با مهلت ۸ ثانیه؛ `HeartbeatAlarmReceiver` قفل ۲۵ ثانیه.
- **`SmsSyncWorker`**: کار یکتای `sms_sync_<logId>` با `KEEP`، تأخیر ۰ تا ۴۵ ثانیه، `MAX_RETRIES = 5`، backoff نمایی؛ برای DRIVER قید شبکه `NOT_REQUIRED` (چون مسیر GSM هم هست) و برای HUB `CONNECTED`.
- **`HeartbeatAlarmManager` / `HeartbeatAlarmReceiver`**: زمان‌بندی هارت‌بیت با `healthCheckIntervalMinutes` (۱ تا ۶۰) و `AlarmManager`؛ `SCHEDULE_EXACT_ALARM` در مانیفست؛ `ServerHealthNotifier` برای هشدار قطع/بازیابی.
- **`BootReceiver`**: راه‌اندازی سرویس/هشدار پس از `BOOT_COMPLETED`، `QUICKBOOT_POWERON` و `MY_PACKAGE_REPLACED`.
- **`SmsNotificationListener`**: سرویس اختیاری اعلان؛ فقط پیامک برنامهٔ SMS پیش‌فرض با فرستندهٔ whitelist و محتوای UTCMS را به `SmsForwardRepository` با `simSlot = "Notification Listener"` می‌فرستد؛ `captureIncomingSms` این رکورد را `SKIPPED` با پیام «در انتظار دریافت مستقیم پیامک و شناسه سیم‌کارت» ثبت می‌کند و به‌عنوان مدرک سیم‌کارت/زمان فرستنده استفاده نمی‌کند.

---

## ۳. بک‌اند این مخزن (Local FastAPI Backend)

> این بک‌اند برای آزمون/توسعهٔ محلی است و **جایگزین BarPro-main** نیست. مسیرهای `bootstrap/*`، `hub-enroll`، صدور بارنامهٔ واقعی و سرویس‌های تولیدی در `BarPro-main` هستند.

| فایل | نقش |
|---|---|
| `backend/app/main.py` | ساخت FastAPI، `SecurityHeadersMiddleware` (`X-Content-Type-Options`، `HSTS`، `X-Frame-Options`)، مدیریت خطاهای یکسان (`RateLimitExceeded` 429، `HTTPException`، `RequestValidationError` 422)، `GET /health` با ping ردیس |
| `backend/app/api/v1/endpoints/rpa.py` | مسیر `sms-forwarder` (و الیاس‌های `webhook`، `{phone}`)، مسیر `sms-gateway` (و `sms-gateway/webhook`، `/sms-gateway/{phone}`، `/sms-inbound-relay`)؛ replay protection با `X-Timestamp`/`X-Nonce`؛ محدودیت ۶۴KB؛ احراز هویت؛ پاسخ `HEALTH_CHECK` با `ready`؛ `RpaWebhookHandler` سازگار قدیمی |
| `backend/app/services/otp_vault.py` | نرمال‌سازی ارقام/شمارهٔ ایران؛ استخراج OTP ۵/۶ رقمی با بافت و فیلتر بانک/تبلیغ؛ idempotency با fingerprint؛ ذخیرهٔ ولت با TTL؛ stream/pubsub؛ `verify_signed_envelope` برای BP1؛ `sms_received_at` با پنجرهٔ آیندهٔ ۹۰ ثانیه و TTL |
| `backend/app/schemas/rpa.py` | `OTP_LENGTHS = (5, 6)` و `is_valid_otp()`؛ مدل‌های `SmsForwarderRequest` (الیاس‌های `phone/driver_phone`، `text/message/message_body`، `sender/phone_number`، `timestamp/receivedTimestamp` و `data` داخلی)، `SmsForwarderCanonicalResponse`، `ErrorResponse`، `OtpWaitResult`، `WaybillStatus`/`WaybillOutcome` |
| `backend/app/core/redis.py` | کلیدهای `rpa:otp:{key}`، `rpa:otp:channel:{key}`، `rpa:otp:idempotency:{fp}`، `rpa:correlation:active:{phone}`، `rpa:lock:driver:{phone}`؛ stream `rpa:otp:stream` و گروه `rpa_workers`؛ `wait_for_otp` با `getdel`/حذف اتمیک، Pub/Sub و بازبینی؛ در نبود Redis واقعی، حافظهٔ درون‌فرایندی |
| `backend/app/core/config.py` | `SMS_FORWARDER_SECRET` (حداقل ۱۶ کاراکتر در production و رد مقدارهای ناامن)، `UTCMS_OTP_WAIT_TIMEOUT_SECONDS=90`، `UTCMS_OTP_TTL_SECONDS=180`، `IDEMPOTENCY_TTL_SECONDS=120`، `DRIVER_LOCK_TTL_SECONDS=120`، `REDIS_URL`، `ENVIRONMENT` |
| `backend/app/core/logging.py` | لاگ امن با ماسک شماره/OTP و `otp_valid` از `is_valid_otp` |
| `backend/app/automation/waybill_enhanced.py` | `EnhancedWaybillManager` و انتقال وضعیت (`OUTCOME_TO_STATUS_MAP`)؛ دریافت OTP از ولت، تزریق در صفحه (`fill`)، تأیید صدور، مصرف اتمیک OTP پس از موفقیت؛ `PLAYWRIGHT_FAILURE`/`NEEDS_REVIEW` |
| `backend/app/workers/arq_worker.py` / `waybill_worker.py` | worker پردازش stream/بارنامه با قفل راننده و `WaybillStatus`؛ در نبود وابستگی‌ها، mock page برای آزمون |
| `backend/app/core/limiter.py` | محدودیت نرخ ۶۰ درخواست در دقیقه برای مسیر دریافت |

جزئیات کامل قرارداد HTTP، کدهای وضعیت و قواعد OTP در [API_DOCUMENTATION.md](API_DOCUMENTATION.md) آمده است.

---

## ۴. مدل امنیتی و رمزنگاری

- **احراز هویت HTTP**: هدر `X-OTP-Webhook-Token` (یا الیاس‌های `X-Forwarder-Secret`/`X-Webhook-Token`/`X-Gateway-Secret`) با مقایسهٔ زمان‌ثابت `hmac.compare_digest`؛ اگر چند هدر مقدار متفاوت داشته باشند `401`؛ توکن خالی/placeholder در production رد می‌شود.
- **توکن محدود به شماره**: مسیر `/sms-forwarder/{phone}` یا `/webhook/{phone}` می‌تواند توکن `HMAC-SHA256(SMS_FORWARDER_SECRET, "barpro-driver-v1:<phone>")` (۶۴ هگز) را بپذیرد؛ حساب کاربری/اعتبارنامهٔ قدیمی در Driver با `SmsFallbackEnvelope.deriveDriverKey` هم‌خوان است.
- **هاب محدود به دستگاه (`HUB1_...`)**: توکن `HUB1_<16hex>_<64hex>` در هدر `X-OTP-Webhook-Token` و امضای درخواست با `X-OTP-Hub-Signature`/`X-OTP-Hub-Device`/`X-OTP-Hub-Timestamp`/`X-OTP-Hub-Nonce`؛ این امضا در سمت Android انجام می‌شود؛ بک‌اند محلی این مخزن هدر امضا را بررسی نمی‌کند و پذیرش `HUB1_...` در `/sms-gateway` به سرور تولیدی `BarPro-main` یا مسیر دارای شماره وابسته است (در `OTP_RECEIVE_SEND_AUDIT_2026-12-06.fa.md` ثبت شده است).
- **پاکت BP1**: امضای HMAC-SHA256 روی `BP1#phone#timestamp#code` (۳۲ هگز از ۱۶ بایت نخست)؛ نبود محرمانگی محتوا؛ مقایسهٔ زمان‌ثابت در هاب و سرور.
- **فعال‌سازی/ثبت‌نام**: RSA 2048 در `AndroidKeyStore`؛ امضای poll با `SHA256withRSA` روی `barpro-bootstrap-v{1,2}\n<nonce>\n<device_id>`؛ پاسخ grant با RSA-OAEP SHA-256/MGF1-SHA1 و AES-256-GCM (IV ۱۲ بایت، tag ۱۲۸ بیت، AAD همان binding)؛ سند `barpro-driver-v1` با توکن ۶۴ هگز محدود به شماره و مسیر `/api/v1/otp/sms-forwarder/<phone>`؛ سند هاب `barpro-hub-v1` با `HUB1_...`؛ capability یک‌بارمصرف حداکثر ۲۴ ساعت.
- **حریم خصوصی/ماسک**: `LogSanitizer` شماره‌ها را `09***` و هر عدد ۴ تا ۸ رقمی (شامل OTP) را `***` می‌کند؛ `ForwardLog` متن/OTP ماسک‌شده را ذخیره می‌کند؛ پاسخ‌های API OTP خام را برنمی‌گردانند و شماره را ماسک می‌کنند؛ Room ستون‌های اعتبارنامه را redacted نگه می‌دارد.
- **مرزهای دسترسی**: مجوزهای مانیفست شامل `INTERNET`، `ACCESS_NETWORK_STATE`، `CHANGE_NETWORK_STATE`، `RECEIVE_SMS`، `SEND_SMS`، `READ_PHONE_STATE`، `READ_PHONE_NUMBERS`، `POST_NOTIFICATIONS`، `FOREGROUND_SERVICE`، `FOREGROUND_SERVICE_DATA_SYNC`، `FOREGROUND_SERVICE_REMOTE_MESSAGING`، `WAKE_LOCK`، `RECEIVE_BOOT_COMPLETED`، `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`، `SCHEDULE_EXACT_ALARM`، `REQUEST_INSTALL_PACKAGES`، `UPDATE_PACKAGES_WITHOUT_USER_ACTION`؛ `READ_SMS` اعلام نشده و درخواست نمی‌شود؛ دسترسی به مخاطبین/مکان/دوربین/فایل/میکروفون وجود ندارد.
- **سیاست ترنسپورت**: HTTP فقط برای میزبان مرکزی `87.107.160.251` روی پورت ۸۰؛ دیگر میزبان‌ها HTTPS؛ `Strict-Transport-Security` در پاسخ‌های سرور محلی تنظیم می‌شود، ولی در HTTP مرکزی رمزنگاری لایهٔ انتقال وجود ندارد؛ توکن و OTP روی HTTP قابل مشاهده‌اند و بایستی دسترسی شبکه محدود شود.

---

## ۵. آزمون‌ها و راستی‌آزمایی (Verification Snapshot — 2026-12-25)

- **JVM:** `testDriverDebugUnitTest` ۴۵۴ مورد (۴۵۲ پاس، ۲ skip) و `testHubDebugUnitTest` ۳۸۶ مورد (۳۷۵ پاس، ۱۱ skip)؛ جمع **۸۴۰ مورد، ۸۲۷ پاس، ۰ شکست/خطا، ۱۳ skip**.
- **Lint:** `driverDebug` و `hubDebug` هر دو `0 errors` (به‌ترتیب ۹۸ و ۹۹ هشدار).
- **APKها:** دو APK نسخهٔ 2.5.2 (کد ۲۱) با امضای نگه‌داشته‌شده و `versionCode=21` تأیید شدند؛ جزئیات در [RELEASE_2_5_2.fa.md](RELEASE_2_5_2.fa.md).
- **تست‌های Android Instrumentation:** `EnrollmentIntentE2ETest`، `DeployedForwarderE2ETest`، `NativeBootstrapCryptoTest`، `NativeRelaySafetyTest`، `NativeUpgradePolicyTest`، `Phase25DriverReadinessE2ETest`، `ServerConfigE2ETest` و `ExampleInstrumentedTest` در `app/src/androidTest`؛ اجرای آن‌ها به دستگاه/شبیه‌ساز نیاز دارد و در snapshot 2.5.2 اجرا نشده‌اند.
- **بک‌اند:** `backend/tests` (پنج فایل، ۱۳۱ تابع آزمون) روی این مک اجرا نشد چون `fastapi`/`pydantic` نصب نیستند؛ کد پایتون دست‌کم `py_compile`-clean است.
- **CI:** `.github/workflows/ci.yml` روی `ubuntu-latest` با JDK 21 فقط `testDriverDebugUnitTest`، `testHubDebugUnitTest`، `lintDriverDebug` و `lintHubDebug` را اجرا می‌کند.
- **محدودیت‌ها:** هیچ آزمون زنده‌ای روی گوشی واقعی، سیم‌کارت واقعی، SMS اپراتور یا صدور بارنامهٔ واقعی در این snapshot اجرا نشده است.

---

## ۶. مستندات مرتبط

- [README.md](README.md) — معرفی، نسخه‌ها و دستورهای ساخت/آزمون
- [ACTIVATION_ENROLLMENT.md](ACTIVATION_ENROLLMENT.md) — قرارداد فعال‌سازی و ثبت‌نام
- [API_DOCUMENTATION.md](API_DOCUMENTATION.md) — قرارداد HTTP و کدهای خطای بک‌اند
- [PROJECT_STRUCTURE.md](PROJECT_STRUCTURE.md) — درخت کامل فایل‌ها
- [AGENTS.md](AGENTS.md) — راهنمای ایجنت‌ها و قاعده‌های تغییرات
- [RELEASE_2_5_2.fa.md](RELEASE_2_5_2.fa.md) — شواهد نسخهٔ جاری
