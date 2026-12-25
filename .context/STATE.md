# Driver SMS liveness fallback restored (2026-12-25, source fix pending release)
- Root cause: the 2.5 relay overhaul replaced SMS-first driver liveness (`sendDriverLiveness`, present at `ae2fbfa`) with HTTP-only health ping (`pingDriverHealth` → `checkHealth`, maxRetries=0, no fallback). With mobile data off, every heartbeat failed at transport level, server presence (`last_seen`/`permissions_observed_at`) went stale after 1200s, and the scheduler deferred submissions as `otp_required_forwarder_unavailable` even though GSM relay to the hub was available.
- Fix (this commit, version 2.5.3/code 22, not yet released): on HTTP transport failure only (`httpStatusCode == null`), `pingDriverHealth` now hands one signed `HEALTH_CHECK` envelope to the modem via `SmsRelayHelper` (hub primary route, same pattern as `testDriverSmsRoute`), throttled to 24h (max 1 SMS/day) via `barpro_driver_health` prefs, matching BarPro's `FORWARDER_SMS_HEARTBEAT_STALE_SECONDS` (default 86400s / 24h). HTTP responses (incl. 5xx) and HTTP success never spend an SMS. Legacy HEARTBEAT outbox rows remain skipped by design.
- Tests: new `driverHeartbeatFallsBackToSmsHealthCheckWhenHttpTransportFails`, `driverHeartbeatSmsLivenessIsThrottledWithinWindow` (verified 23h throttled / 24h allowed), `driverHeartbeatDoesNotSendSmsWhenHttpSucceeds`, `driverHeartbeatDoesNotSendSmsWhenHttpReturnsServerError`; `automaticHealthDoesNotFallBackToSmsWhenServerIsUnreachable` intentionally reversed to `automaticHealthFallsBackToSmsHealthCheckWhenHttpTransportFails`. Red was watched, then green.
- Next step: build/sign 2.5.3, install on the affected driver handset, and verify both modes on device (HTTP heartbeat fresh; data off → presence switches to sms_health_check once per 24h). No tag/release/push in this step unless owner asks.

# History rewrite — PII purge of tag v2.5.2 (2026-12-25, owner-approved)
- Owner explicitly approved history rewrite + force-push to purge the single real driver phone occurrence (test file, published tag tree) that remained in GitHub history after the earlier main-only sanitization below.
- Rewrite (git-filter-repo, in a separate clone): replaced that one number with synthetic `09120000001` across all history, and corrected `releases/v2.5.2/SOURCE_INPUTS.json` (test-file blob sha256 + `source_commit`). New hashes: code commit `89f8cb2f019dc1d9daa00bf3f3ebd150f768b0d4` (tag `v2.5.2`), docs commit `3af558ee83396df01e712d02abcd35f16caf6075`, sanitization commit `910bc8a5528d8df7fdd071253174762e171fab2a`; this docs commit follows on `main` and updates remaining short-hash references in current docs. Tag-tree diff vs pre-rewrite code commit: only that test file, one line. Production source and APKs unchanged (Driver `912bf067…4c756e`, Hub `6eaa747c…bbd0d`); purged-number occurrences after rewrite: 0 in all refs and in `git log --all -S` history.
- Pre-rewrite full-history bundle backup kept privately outside the repo (sha256 `7c6c56700308af0f125738a25d2ca8a08c70efaf762a25f8357375e3cb41a4c1`). Older entries below that reference pre-rewrite hashes are superseded by this entry.
- Remaining limits unchanged: hub/server operational numbers remain as documented APK defaults (not driver PII); legacy workers 1–3 still unreachable (see entry below); real-SMS/UTCMS field verification still open.

# Re-verification & PII sanitization (2026-12-25, follow-up to 2.5.2)
- Re-audited 2.5.2 source, server fleet, logs, release artifacts and tests after publishing `v2.5.2`.
- Found and fixed test-source PII: `app/src/test/java/com/example/DriverHeartbeatAndProbeReliabilityTest.kt:53` used a real driver phone in `driverPhone`; replaced with synthetic `09120000001`. The published tag `v2.5.2` / commit `89f8cb2` is immutable and still contains the old value in GitHub history/source archives; no APK change (test-only file), APK hashes and `SOURCE_INPUTS.json` for `89f8cb2` remain unchanged. History rewrite/purge requires explicit owner approval (not done).
- Fresh tests (this turn, after sanitization): Driver 454 (452 pass, 2 skip), Hub 386 (375 pass, 11 skip), 0 failures/errors; fresh `--rerun-tasks` lint passed: `driverDebug` 0 errors/98 warnings, `hubDebug` 0 errors/99 warnings.
- Server evidence: `barpro-backend`, `barpro-scheduler`, `barpro-worker-1`, `barpro-beat` and `barpro-plus-worker-5..9` all report release revision `01bae120747244c81ad61516693a51a3a9bad6c9` (= `BarPro-main` origin/main), health `healthy`; `GET http://87.107.160.251/api/v1/otp/health` = 200 healthy. Hex SHA-256 of the 6 core forwarder Python files inside `barpro-backend` and `barpro-worker-1` matches `01bae120` byte-for-byte. Note: Docker `org.opencontainers.image.revision` labels show `799bcace…`/`aeb7baff…`/`c0f5578f…` (base image build-time labels); authoritative release label is `io.barpro.release.revision=01bae120…`.
- Fleet reachability gap: legacy worker-1..3 IPs (`87.107.109.185`, `87.107.3.209`, `87.107.3.216`) timed out on TCP/22 from this machine, from worker-7 and from central during this recheck; only 6 hosts (central + workers 5–9) were verified live. Legacy workers should be rechecked from inside the network / confirmed retired.
- Server logs (24h): backend handled `/api/v1/otp/sms-forwarder` 1,034, `/api/v1/otp/sms-forwarder/{phone}` 1,576, `/api/v1/otp/sms-gateway` 885, `/api/v1/otp/health` 7, `bootstrap/*` 2,493; uvicorn statuses for sms-forwarder 570×200 + 464×401, `{phone}` 1,574×200 + 1×503, `sms-gateway` 883×200 + 1×503; nginx logged 2 OTP 503s (proxied from backend) and 0 OTP 502/504 in 24h. Worker-7 showed 13 `mobile_login_rejected result_code=4001 message=کاربری با این مشخصات در سامانه یافت نشد.` warnings in 24h (UTCMS system/credential rejection, not SMS forwarder delivery). No worker OTP-related error logs in 24h.
- `BarPro-main` untouched (dirty unrelated shipping/gps files preserved).

# 2.5.2 driver reliability fixes & public GitHub release — 2026-12-25
- Goal: fix repeated disconnect alert double-count / duplicate heartbeat restart burst, distinguish HTTP 502/504, extend driver SMS probe polling; build signed APKs and publish GitHub release `v2.5.2` (superseding `v2.1.15`); verify server fleet.
- Source commit: `89f8cb2f019dc1d9daa00bf3f3ebd150f768b0d4` on `main` (`BARPRO_VERSION_CODE=21`, `BARPRO_VERSION_NAME=2.5.2`); tag `v2.5.2` on this code commit; docs/release metadata commit follows.
- Code fixes (8 files): `ServerHealthMonitor.kt` (`stateLock`/`periodicLock`, 30s failure debounce per profile, one alert per active incident, `restartIfActive`), `SmsForwarderService.kt` (`restartIfActive=false`), `SmsForwarderClient.kt` (distinct 502/504 messages + HTTP code on other 5xx), `ServerHealthNotifier.kt` (502/504 pass-through), `SmsForwardRepository.kt` (probe polling 25×3s, 75s timeout, continue on transient IO/retryable 5xx), `DriverForwardingStrategyTest.kt` (debounce expectation), new `DriverHeartbeatAndProbeReliabilityTest.kt` (6 cases), `gradle.properties`.
- Verified: JVM tests Driver 454 (452 pass, 2 skip), Hub 386 (375 pass, 11 skip) = 840 cases, 827 passed, 13 skipped, 0 failures/errors; lint `driverDebug` 0 errors/98 warnings, `hubDebug` 0 errors/99 warnings. APKs (non-debuggable, Scheme v2 signer `e8a9dec1…868549f5`, no `barpro_hub_install.json`, 216 source inputs): Driver `912bf0678b0a51ef4145f495f1abd0bf0fec179ca5a097787a2be6bb084c756e` (4,437,210 B), Hub `6eaa747c7704cf0ab850ed9dad386541b2991d28ca9bf34e3096b65702fbbd0d` (4,469,962 B). `releases/v2.5.2/` has both APKs, `INSTALL.fa.md`, `SOURCE_INPUTS.json` (216), `VERIFICATION.json`, `SHA256SUMS`.
- Server fleet: all 9 BarPro hosts checked healthy on backend `01bae120747244c81ad61516693a51a3a9bad6c9` (= `BarPro-main` origin/main) and nginx/squid `c0f5578fb1f3ad3c0205732359eabb5f2e8da4ca`; `GET http://87.107.160.251/api/v1/otp/health` returned 200 healthy; diff `6004a6b6..01bae120` had zero changes to forwarder backend files, so no server deploy needed; no Forward BarPro APK host on servers (`/opt/barpro-mobile-access` is separate app v2.2.2, untouched). Distribution is GitHub Release direct APK (update/config URLs blank in 2.5.x).
- Docs updated: `RELEASE_2_5_2.fa.md`, `INSTALL_2_5_2.fa.md`, `README.md`, `CHANGELOG.md`, `AGENTS.md`, `PROJECT_STRUCTURE.md`, `ARCHITECTURE.md`, `API_DOCUMENTATION.md`, `USER_GUIDE.md`, `PRIVACY_POLICY.md`, `ACTIVATION_ENROLLMENT.md`, `.context/STATE.md`; 2.5.1 docs marked historical.
- Next task: field verification on real driver/hub handsets (install/upgrade, real carrier SMS, panel driver registration, UTCMS issuance). Signed channel `.signed` manifests not re-minted (blank channel URLs; private ECDSA key unavailable); offline `.signed` assets inside APKs remain previous ones. Avoid PII/secrets; `BarPro-main` dirty unrelated shipping/gps files untouched.

# Docs audit aligned to source `5569b2b` — 2026-12-19
- Goal: review/update/complete all docs, match them to current source, verify, and push to GitHub.
- Verified against current tree: `testDriverDebugUnitTest` 448 tests (446 pass, 2 skip) and `testHubDebugUnitTest` 380 tests (373 pass, 7 skip), 0 failures/errors; `lintDriverDebug`/`lintHubDebug` 0 errors (98/99 warnings). `apksigner`/`aapt2` confirmed 2.5.1 APK hashes/signer/version (`20`, `2.5.1-driver`/`2.5.1-hub`, minSdk 24/targetSdk 36, non-debuggable, no private Hub asset); DEX contains the central HTTP URL/headers and no `https://87.107.160.251`. `gh release list` confirms `v2.1.15` (code 18) is still Latest; 2.5.1 is local-only.
- Docs rewritten/aligned: `README.md`, `AGENTS.md`, `ARCHITECTURE.md`, `API_DOCUMENTATION.md`, `USER_GUIDE.md`, `PRIVACY_POLICY.md`, `PROJECT_STRUCTURE.md`, `ACTIVATION_ENROLLMENT.md`, `RELEASE_2_5_1.fa.md`, new `INSTALL_2_5_1.fa.md`, `CHANGELOG.md`.
- Dated docs marked historical/snapshot and broken local links fixed: `RELEASE_2_5.fa.md`, `INSTALL_2_5.fa.md`, `RELEASE_2_1_15.fa.md`, `INSTALL_2_1_15.fa.md`, `RELEASE_2_1_8.fa.md`, `INSTALL_2_1_8.fa.md`, `RELEASE_2_1_9.fa.md`, `INSTALL_2_1_9.fa.md`, `RELEASE_2_1_4.md`, `RELEASE_2_1_5.md`, `RELEASE_2_1_6.md`, `AUTOMATIC_ACTIVATION.md`, `HUB_CREDENTIAL_VERIFICATION.md`, `OTP_RECEIVE_SEND_AUDIT_2026-12-06.fa.md` (post-audit status added: 5-digit OtpExtractor fixed; local backend gaps remain), `FLEET_RELAY_VERIFICATION_2026-12-08.fa.md`, `releases/v2.1.15/INSTALL.fa.md`.
- Remaining limits (unchanged): `backend/tests` not run on this Mac (no `fastapi`/`pydantic`, only `py_compile`-clean); local backend lacks bootstrap/enroll/resolve-driver/hub-enroll, Hub signature verification, `SMS_PROBE_STATUS`/`OTP_RECEIPT_STATUS`; probe relay via `/sms-gateway` returns 503; `RpaWebhookHandler` ignores `received_at`; real handset install, carrier SMS, panel registration and live `challenge → prove → grant → heartbeat`/UTCMS remain open. `gradle/gradle-daemon-jvm.properties` intentionally untracked.


# Phase-1 activation fixes & 2.5.1 (code 20) local APKs — 2026-12-18
- Source commit: `5569b2b` on `main` (paired with BarPro fleet release `6004a6b6` on all 9 hosts / 13 Python roles).
- Built & verified local signed release APKs with `-PBARPRO_VERSION_CODE=20 -PBARPRO_VERSION_NAME=2.5.1` (now persisted in `gradle.properties`):
  - `app/build/outputs/distribution/Forward-BarPro-2.5.1/Forward-BarPro-Driver-2.5.1.apk` (`fed86341e2493547ebca4246a502823351a7695e1b7d5e311295d1327cc3c8cb`)
  - `app/build/outputs/distribution/Forward-BarPro-2.5.1/Forward-BarPro-Hub-2.5.1.apk` (`295d9f30edcb7a8c76d9eb2390c49a487222274929f8efb65e795c55a65ddc75`)
  - Both: v2 verified with retained signer `e8a9dec1…868549f5`, non-debuggable, no private Hub asset; DEX matches `http://87.107.160.251/api/v1/otp/sms-forwarder`, `09966567754`, `09047119812`, `X-BarPro-Bootstrap-Reason`, `sim_origin_mismatch`, no `https://87.107.160.251`.
- Docs updated: `RELEASE_2_5_1.fa.md`, `README.md`, `CHANGELOG.md`, `ACTIVATION_ENROLLMENT.md`, `gradle.properties`, `.context/STATE.md`.
- Note: GitHub latest tag/release is still `v2.1.15` (code 18). Field installation, panel driver registration, and live `prove → grant → heartbeat` remain open.

# Antigravity v2.1.15 OTP contract & activation stage release — 2026-12-08
## انتشار عمومی v2.1.15 (code 18) و پاکسازی v2.1.14
### هدف جاری
انتشار نسخه 2.1.15 با قرارداد یکسان OTP (۵/۶ رقمی)، رابط فعال‌سازی گام‌به‌گام راننده و اثبات زندهٔ BPA1 در هاب؛ سپس باقی‌ماندن فقط 2.1.15 در لوکال/GitHub.
### کارهای انجام‌شده
دو commit کد روی main: `ae2fbfa` (OTP contract) و `5ecfe72` (BPA1 inline). build/آزمون‌ها روی درخت تمیز همین منبع: `testDriverDebugUnitTest` 397 آزمون (395 pass، 2 skip) و `testHubDebugUnitTest` 335 آزمون (334 pass، 1 skip) — جمع 732/729 pass/0 fail/0 error/3 skip. چهار lint variant صفر خطا/88 هشدار. `assembleDriverRelease` و `assembleHubRelease` با signer نگه‌داشته‌شده `e8a9dec1…` (nondebuggable، `OverwritingInputMerger.<init>` تأییدشده، بدون asset خصوصی) ساخته شدند: Driver `b9f397d5…` (4436976 bytes) و Hub `dff3981b…` (4453360 bytes). `SOURCE_INPUTS.json` با 212 ورودی مطابق `ae2fbfa…` و بدون تغییر پس از build; چهار سند کانال با کلید ECDSA نگه‌داشته‌شده امضا/verify و چهار کنترل منفی رد شد. tag `v2.1.15` روی `ae2fbfa…` و انتشار GitHub با assets.
### فایل‌های تغییریافته
`releases/v2.1.15/*`, `RELEASE_2_1_15.fa.md`, `INSTALL_2_1_15.fa.md`, `CHANGELOG.md`, `README.md`, `.context/STATE.md` و حذف `releases/v2.1.14/`, `RELEASE_2_1_14.fa.md`, `INSTALL_2_1_14.fa.md`.
### تسک دقیق بعدی
تأیید readback دانلود tag/latest و حذف release/tag قدیمی v2.1.14 از GitHub؛ سپس در صورت نیاز، mint و ساخت installer خصوصی هاب برای گوشی خام (capability یک‌بارمصرف ۲۴ ساعته، خارج از Git/public).
### تصمیمات فنی و چرا
نسخه از `gradle.properties` (`BARPRO_VERSION_CODE=18`, `BARPRO_VERSION_NAME=2.1.15`) می‌آید و تگ روی commit کد (`ae2fbfa`) ثابت می‌ماند؛ commit مستندات بعدی ورودی‌های کامپایل را تغییر نمی‌دهد. تغییرات OTP با تأیید مالک داخل 2.1.15 کامیت شدند. APK خصوصی هاب در این انتشار ساخته نشد چون هاب فعلی روی 2.1.15 کار می‌کند و capability معتبر در دسترس نبود.
### نکات حساس و موانع
`backend/tests` روی این ماشین اجرا نشد (نبود `fastapi`/`pydantic`)؛ سه رگرسیون Python فقط `py_compile`-clean هستند. نصب/SMS/صدور واقعی، تست میدانی و installer خصوصی هاب جزو این پذیرش نیستند. `gradle/gradle-daemon-jvm.properties` عمداً untracked است.

# Antigravity v2.1.14 Hub SIM-attribution fix & release — 2026-11-27
## 2026-12-05 — Hub relay sender gate completed & JVM suites verified
### هدف جاری
تکمیل رفتار «هاب = رله هر فرستنده» پس از ff0cf69 و تأیید تست‌ها روی این ماشین.
### کارهای انجام‌شده
دو گیت باقی‌مانده که فرستنده‌های غیرهماهنگ را برای هاب هنوز رد می‌کردند همراستا شد: `SmsForwardRepository.transmitClaimedLog` لیست هماهنگ را فقط در نقش DRIVER اعمال می‌کند و استخراج OTP هاب از `OtpExtractor.extractUtcMsOtpNoSenderGate` می‌آید؛ `SmsReceiver` نیز لیست هماهنگ را فقط در نقش DRIVER اعمال می‌کند. تست‌های `HubDurableEnqueueTest` (بازگرداندن ریست `sDefaultInstance` وورک‌منیجر) و `DriverForwardingStrategyTest` (assertهای DRIVER-aware) اصلاح شدند.
اجرای `./gradlew --offline testDriverDebugUnitTest testHubDebugUnitTest`: Driver ۳۸۸ (۳۸۶ pass، ۰ fail، ۲ skip)، Hub ۳۲۹ (۳۲۸ pass، ۰ fail، ۱ skip) — BUILD SUCCESSFUL. کامیت 3acf3c8 و push به origin/main.
### فایل‌های تغییریافته
app/src/main/java/com/example/data/repository/SmsForwardRepository.kt, app/src/main/java/com/example/receiver/SmsReceiver.kt, app/src/test/java/com/example/DriverForwardingStrategyTest.kt, app/src/test/java/com/example/HubDurableEnqueueTest.kt, .context/STATE.md.
### تسک دقیق بعدی
انتشار نسخه بعدی (assembleRelease + امضای کانال + نصب درجا) پس از تأیید APK؛ `gradle/gradle-daemon-jvm.properties` همچنان untracked است و package نمی‌شود.
### تصمیمات فنی و چرا
گیت فرستنده در سه لایه وجود داشت (`SmsForwarderClient`، `SmsForwardRepository`، `SmsReceiver`)؛ لایه کلاینت در ff0cf69 درست شد و دو لایه دیگر اکنون هم‌راستا شدند. ریست WorkManager در تست لازم است چون `sDefaultInstance` بین کلاس‌های تست در یک sandbox باقی می‌ماند.
### نکات حساس و موانع
رفتار هاب با SMS واقعی و نصب درجا هنوز اعتبارسنجی نشده؛ تست‌ها روی JVM/Robolectric هستند.
## 2026-12-04 — Repo alignment: main fast-forward, hub-relay delta committed, tooling state ignored
### هدف جاری
همگام‌سازی مخزن فورواردر (لوکال، GitHub) و تمیز کردن وضعیت git مطابق سیاست main-only.
### کارهای انجام‌شده
main به d2f2e84 (GitHub) fast-forward شد؛ تغییرات محلی در انتظار (Hub relay بدون گیت فرستنده، OtpExtractor بدون sender-gate برای هاب، ساده‌سازی HubDurableEnqueueTest، به‌روزرسانی HubDirectForwardTest/SmsParserTest) در کامیت ff0cf69 ثبت و به origin پوش شد؛ .pytest_cache از tracking خارج و پوشه‌های ابزار محلی (.idea/.agents/.codeclone) به .gitignore اضافه شد. snapshot قبلی در stash «pre-merge-snapshot-2026-12-05» حفظ شد.
### فایل‌های تغییریافته
app/src/main/java/com/example/network/SmsForwarderClient.kt, app/src/main/java/com/example/otp/OtpExtractor.kt, app/src/test/java/com/example/HubDurableEnqueueTest.kt, app/src/test/java/com/example/SmsParserTest.kt, app/src/testHub/java/com/example/HubDirectForwardTest.kt, .gitignore, .pytest_cache (untracked), .context/STATE.md.
### تسک دقیق بعدی
اجرای testDriverDebugUnitTest/testHubDebugUnitTest برای تأیید رفتار جدید استخراج OTP، سپس تصمیم انتشار نسخه بعدی.
### تصمیمات فنی و چرا
هیچ شاخه دیگری وجود نداشت (main-only)؛ ادغام = fast-forward + کامیت دلتای محلی؛ حذف نکردن stash برای بازیابی‌پذیری.
### نکات حساس و موانع
رفتار استخراج OTP در نقش هاب تغییر کرده (هر فرستنده)؛ تست‌ها روی این ماشین اجرا نشده و باید قبل از انتشار verify شوند.

Current release `v2.1.14` (`versionCode=17`, source commit `70125d203b4b3265b3223f0b6812e7cc0c7e6545`, tag `v2.1.14`) preserves all `v2.1.13` hardening (`OverwritingInputMerger` R8 keep, `ServerClock`, `RemoteConfig`, Hub direct OTP forwarding, `SmsParser` triggers, Keystore `SKIPPED` logging, STOP/consent/RSA/Central HTTP80) and fixes Hub direct-SMS SIM misattribution caused by digits in Android `subId` (e.g. `SIM 1 (Sub #2)`, `SIM 1 (Sub #12)`, `Sub #2`):
- **Structured SIM slot & target detection (`DriverSmsSubscription.kt`, `SmsReceiver.kt`, `SmsForwarderClient.kt`)**:
  - Uses `SubscriptionManager` and `TelephonyManager.createForSubscriptionId(subId)` (when `READ_PHONE_STATE` is granted) to resolve real slot index (`simSlotIndex + 1`) and carrier/line number (`MCC/MNC`, carrier name, subscription number).
  - Emits integer `sim_index` and verified `hub_target_phone` on Hub direct `forwardMessage` payloads alongside `sim_slot` and `hub_numbers`, paired with strict `BarPro-main` server routing (`hub_target_phone` -> `sim_index` -> `^SIM ([1-9][0-9]*)\b`).
- Verified: `testDriverDebugUnitTest` (`368` total, `366` passed, `0` failed, `2` optional skips), `testHubDebugUnitTest` (`311` total, `310` passed, `0` failed, `1` optional skip — includes `HubDirectForwardTest.structuredSimIndexIgnoresSubIdDigitsAndExtractsExplicitSlot`), 4 Lint variants (`0` errors, `104` warnings each), public release APKs (`Forward-BarPro-Driver-2.1.14.apk` sha256 `db9f36309929827468d5ec4fb7b2d99e963a5f1d14ef32c761bdf6bbe2f56ef7`, `Forward-BarPro-Hub-2.1.14.apk` sha256 `405844e85f81a7121a689954e07d43f3051be03e3a5c4a8ece0a455eaba15a6f`, `OverwritingInputMerger.<init>()` verified in DEX, nondebuggable, no private asset, signer `e8a9dec1977df7b260a99979d3c58867d01a00f5dfc587034e33513d868549f5`), `20/20` HTTP 200 tag/latest downloads + `8/8` `.signed` verifications, superseded `v2.1.13` removed from GitHub/repo, and stale `2.1.11`/`2.1.12` APKs cleaned from `app/build/outputs/distribution/`. Private Hub `2.1.14` APK built outside Git/public (`sha256` `f2e24d6e6526fba97e37fa42567a6e06fc65be05402ca7c631b191732c6aaf6c`, mode `0600`, clean public Hub rebuild confirmed without `assets/barpro_hub_install.json`).

# Antigravity v2.1.13 Hub direct-SMS, SmsParser & Keystore visibility release — 2026-11-27 (superseded)

Current release `v2.1.13` (`versionCode=16`, source commit `e53aaceefe19c729f79c2ce81e22847777d92933`, tag `v2.1.13`, docs/release commit `500ffd8`) preserves all `2.1.11`/`2.1.12` hardening (`OverwritingInputMerger` R8 keep, `ServerClock` sync, `RemoteConfig` persistence, STOP/consent/RSA/Central HTTP80 boundaries) and fixes:
- **Hub direct SMS (`SmsForwarderClient.kt`, `SmsForwardRepository.kt`)**:
  - Exempts `isHubApp` from the `recipientPhone.isBlank()` pre-check in `SmsForwardRepository.transmitClaimedLog` (`!isHubApp && activeLog.recipientPhone.isBlank()`) and passes `requireRecipient = !isHubRole` in `SmsForwarderClient.forwardMessage`.
  - Attaches `hub_numbers` (`fallbackServerPhoneNumber`, `hubIrancellPhoneNumber`) in direct Hub `forwardMessage` payloads so paired `BarPro-main` `48411db4` attributes authenticated Hub direct SMS to verified `HUB_NUMBERS` after single-flight resolution.
- **`SmsParser.kt` & `OtpExtractor.kt`**:
  - Adds strong Persian OTP triggers (`کد تایید`, `کد تأیید`, `کد تائید`, `رمز یکبار مصرف`, `کد فعالسازی`, `کد امنیتی`, etc.) to `isUtcmsSms` while rejecting non-transit app content (`اپلیکیشن خرید`, etc.) in `isBankOrAdContent`.
  - Allows `5000`/`9000` trunk prefixes when `hasExplicitTransitKeywords` is true and not blocked content (preserving `isBankOrAdSender("5000123456") == true`).
- **Keystore failure visibility & accurate permission/clock checks (`SmsForwardRepository.kt`, `SmsReceiver.kt`)**:
  - Catches `getConfig()` / `getOrCreateOutboxKey()` failures in `captureIncomingSms`, records a `ForwardStatus.SKIPPED` `ForwardLog` with explicit Keystore failure reason, and surfaces a warning notification instead of dropping silently.
  - Splits disabled vs missing SMS permission `SKIPPED` messages and aligns timestamp checks with `ServerClock.calibratedNow(appContext)`.
- Verified: `testDriverDebugUnitTest` (`368` total, `366` passed, `0` failed, `2` optional skips), `testHubDebugUnitTest` (`310` total, `309` passed, `0` failed, `1` optional skip), 4 Lint variants (`0` errors, `103` warnings each), public release APKs & `20/20` HTTP 200 tag/latest downloads + 8 signed payloads verified (`Forward-BarPro-Driver-2.1.13.apk` sha256 `02bb63b657e03bba01b53092135a884db7c4308a83666d264189c3fa10f0047c`, `Forward-BarPro-Hub-2.1.13.apk` sha256 `b16fe30d88bc08be9fe15317a14061ef67e2eb37d17ca6ec3843f1172335c80f`, signer `e8a9dec1977df7b260a99979d3c58867d01a00f5dfc587034e33513d868549f5`). Private Hub `2.1.13` APK built outside Git/public (`sha256` `8a297b0c5569ca33a318ba63eb0427c27ecfd78531d8a892d7978a22f6912d4e`, clean public Hub rebuild confirmed without `assets/barpro_hub_install.json`).

# Antigravity v2.1.11 production fixes, live verification & release — 2026-11-26

Current release `v2.1.11` (`versionCode=14`, source commit `19fcd347d0d3e2f33c4a38f850fc4ed8c3b55efd`, tag `v2.1.11`) fixes all production issues found during runtime/code audit across both Driver and Hub roles while preserving STOP, consent, private keys/profiles, and Central HTTP80 (`http://87.107.160.251`) security boundaries:
- Monotonic `ServerClock` HTTP `Date` synchronization and clock-skew `410`/`422` retry in `SmsForwarderClient`, `EnrollmentClient`, `BootstrapClient`, `SmsReceiver`, and `SmsForwardRepository`.
- `RemoteConfig` JSON persistence across restarts (`RemoteConfigClient`, `MaintenanceWorker`, `UpdateStore`, `SmsForwarderApp`, `SmsForwardRepository`) and `remoteKeywords` wiring in `SmsParser`.
- Preserving `SENT_VIA_SMS_PENDING_SYNC` outbox status on Driver GSM fallback HTTP errors, bounding fast cellular acquisition & timeout, and caching PBKDF2-derived keys in `AesEncryptionUtils`.
- Single-SIM Hub validation & cleanup (`HubInstallContract`), dynamic `BuildConfig.DEFAULT_ENDPOINT_URL` in `ServerConfigScreen`/`SmsForwarderClient`, `MainActivity` versionCode string fix, notification permission checks, `canInstallPackages` user notification (`AppUpdateManager`/`UpdateNotifier`), and optional `READ_PHONE_STATE` prompt on `needsSmsSelection` (`ManagedDriverScreen`).

Verified JVM suite: 673 cases (670 passed, 0 failed, 0 errors, 3 optional loopback skips — Driver 364/366 + 2 optional skips, Hub 306/307 + 1 optional skip); 4 lint variants (`0` errors, `103` warnings each); `aapt2` & `apksigner` verified (`Forward-BarPro-Driver-2.1.11.apk` sha256 `b56d3502cba29922126977d00ded7a4486633312259e0be46a9878489197a9ef`, `Forward-BarPro-Hub-2.1.11.apk` sha256 `f9f89a0e58a236e85ab4fbd79470f107`, signer sha256 `e8a9dec1977df7b260a99979d3c58867d01a00f5dfc587034e33513d868549f5`, 200 build inputs unchanged at `v2.1.11`); and live Android 16 `emulator-5556` in-place upgrade, RTL UI inspection, synthetic SMS capture, STOP preservation, and HTTP webhook reachability (`http://87.107.160.251` -> HTTP `401` on synthetic profile, 0 crashes). Superseded `releases/v2.1.10`, `RELEASE_2_1_10.fa.md`, and `INSTALL_2_1_10.fa.md` removed so only `v2.1.11` remains. Real carrier SMS & live driver issuance still require physical handset validation.

# Antigravity 4230d53f communication correction & v2.1.10 release — 2026-11-25 (superseded)

Current release `v2.1.10` (`versionCode=13`, source commit `1eebae1215b2e6a7edd993793549a0a81a7ef5c8`, tag `v2.1.10`) supports selected Central HTTP80 (`http://87.107.160.251`) across enrollment, private Hub grants, saved profiles, RSA signing and delivery; other cleartext origins remain closed. Shared-root authority stays retired. STOP/consent/credential/original-clock/mandatory-update checks survive SQL waits and each HTTP retry. Inquiry preserves the original SMS clock and fails closed when VPN cellular acquisition fails. Routine Hub heartbeat uses the owning repository once; notifications distinguish carrier delivery (`SmsReceiver` HTTP 2xx) from non-2xx failure.

Verified Driver/Hub JVM gate (`android-final-native-v3`): 663 passed (Driver 361/361 + Hub 302/302, 0 failures, 0 skipped), 4 lint variants with 0 errors, `aapt2 dump badging` & `apksigner verify` confirmed (`Forward-BarPro-Driver-2.1.10.apk` sha256 `4f63d8b085bdb87180ccfd79d79b4ba810530c9cf9dde625e8b45bebfa4d7993`, `Forward-BarPro-Hub-2.1.10.apk` sha256 `8c9f74d394dcb94dfae916d71bec35e35fbd77daa007d6f2188516b43e8a3e03`, signer sha256 `e8a9dec1977df7b260a99979d3c58867d01a00f5dfc587034e33513d868549f5`, 198 Android inputs unchanged). Signed channel manifests (`barpro-driver.{config,update}.signed`, `barpro-hub.{config,update}.signed`) verified OK. Superseded `releases/v2.1.8` and `releases/v2.1.9` removed per owner instruction so only `v2.1.10` remains. Handset install, live carrier SMS delivery, and government issuance remain outside software verification.

<!--schema:2.0.0-->
<!--agent:codex-robot-forwarder-stability-20261120-->
<!--timestamp:2026-11-21T02:21:14.593055+00:00-->

# هدف جاری
تحویل نرم‌افزار، انتشار main و رسیدهای مستقل تکمیل شده‌اند؛ همگام‌سازی مستندات نهایی و بستن worktreeها در رسید پایانی همین نشست ثبت می‌شود.

## کارهای انجام‌شده
مستندات اصلی هر دو مخزن با source ثابت و staging/تغییرات دیگر محفوظ، روی main گیت‌هاب ثبت و بازخوانی شدند. نخستین checkpoint مستندات BarPro:e4111e0b47db26e6fc9c3ed602cc041839fc401e وSMS:9123903aa263c91bb3346dc2df700da12e152276. تگ عمومیv2.1.9 درگیت‌هاب به26e0800d متصل است؛ نبود آن درnamespace تگ محلی، خطای APK نیست. runtimecb92c171 رویهشتنقش/چهارسرور،backup/migration،root401/TLS،egress/consumers/Beat وکانال عمومی با رسیدهای تاریخ‌دار مستقل تأییدند. Hubخصوصی ساخته ولی redeem/نصب نشده است.

## فایل‌های تغییریافته
فقط checkpoint مستندات/STATE به‌روز شد. ورودی‌های آزمودهٔ731BarPro و203Android به‌علاوهٔR8،runtime،APK/tag،signer/RSA/profile و تنظیمات خصوصی ثابت‌اند. SESSION_LOG،Sentry/Grafana وIDE/cache/GradleJVM نامرتبط وstaging محفوظ‌اند.

## تسک دقیق بعدی
پس ازتحویل،نصب درجاHubخصوصی،مجوز/رضایت/اینترنت وhealth امضاشدهٔهمان دستگاه؛سپسDriver وproof شمارهٔثبت‌شده،SMS/receipt/binding واقعی. صدور تازه فقط ازمسیرnative مجاز باtracking/confirmed وSTART/END همان سند ارزیابی می‌شود. آمار باeligible/sent/robot-issued/external/ambiguous جدا اندازه‌گیری شود.

## تصمیمات فنی و چرایی
commit مستندات ورودی اجرایی را تغییر نمی‌دهد؛runtimecb92 وtag26e به سورس ثابت متصل می‌مانند. checkout نهایی سرورها باfetch+ff-only وjournal تازه،بدونrecreate سرویس و با حفظenv/TLS/infra/staging منتقل می‌شود. نتیجهٔعملیاتی اینfollow-through درFINAL_DELIVERY_READBACK.json بیرونGit مرجع است؛هیچAPPLY/mint/sync قدیمی replay نمی‌شود.

## نکات حساس و موانع
انسان هنوز نسخهٔجدید نصب نکرده وSMS دریافت/وارد نشده است. آخرینsnapshot01:19UTC:29راننده/صفرactive،Hubقطع و135visibleowned روز۲۰نوامبر؛پنجissued همگیexternal/صفرrobot. سهpendingOTP بدونclaim/ACK/delete/replay محفوظ‌اند. eligible/نرخبیشینه/clearance دولتی نامعلوم‌اند. اسناد مبهم/نرم‌حذف،clock/day/quota/attempt/slot/fence وSTOP/consent/RSA محفوظ‌اند. هیچمجوزInsert برایخواندن آمار صادرنشد.

<!-- Earlier dated checkpoints preserved below. -->

<!--schema:2.0.0-->
<!--agent:codex-robot-forwarder-stability-20261120-->
<!--timestamp:2026-11-21T02:06:07.177230+00:00-->

# هدف جاری
تحویل نرم‌افزاری۲.۱.۹/code12 وHub خصوصی؛ ثبت/push مستندات نهایی وشاهدهای گوشی باقی‌اند.

## کارهای انجام‌شده
main-only محلی/GitHub وtag ثابت26e0800d باbundle خصوصی بازیابیrefهایحذف‌شده تأیید شدند. دهasset،20GET دقیق200،هشتامضا وچهارtampernegative باoptional/minimum0 وکلیدنگه‌داشته‌شده ثبت‌اند.612JVM،سهskipاختیاری وچهارlint صفرخطا/82هشدار.203ورودی پایه ثابت وR8 مستقل؛ backend جدا194آزمون/25nativeinputs دریافت‌کنندهٔproduction نیست. BarProcb92 رویهشتنقش/چهارسرور×486فایل باroot401/TLS تأیید شد. Hub خصوصی پسازcutover ساخته و خارجGit نگهداری شده؛ redeem/نصب نشده است.

## فایل‌های تغییریافته
AGENTS،README،CHANGELOG،RELEASE،INSTALL،STATE وmetadata دقیقreleases/v2.1.9 به‌علاوهٔمکملR8. filename خصوصی اصلاح شد. APK/tag/source/کلید/profile ثابت‌اند؛ IDE/cache/.agents/GradleJVM نامرتبط وstaging محفوظ‌اند.

## تسک دقیق بعدی
کامیت/push صریح همراهSTATE وreadback main/tag/latest؛حفظignored لازم وarchiveworktree مالکیت‌دار. نصب درجاHub خصوصی با مجوز،رضایت واینترنت، سپسDriver وhealth/SMS/binding واقعی. قابلیت مصرف‌شده/منقضی دوبارهredeem یاmint نمی‌شود.

## تصمیمات فنی و چرایی
metadata/tag/publicassets ثابت‌اند؛تصحیح دامنه203/R8 درمکمل جدا ثبت شد. privateprofile/capability/APK بیرونGit/public می‌مانند. subjectAndroidDebug باdebuggableAPK یکی نیست؛signer قبلی حفظ شد. شکست کپیR8،system-onlyTLS وO_EXCL دررسیدها محفوظ‌اند.

## نکات حساس و موانع
انسان SMS دریافت/وارد نکرده ونسخهٔجدید نصبنشده است.29راننده/صفرactive،Hub قطع وصدور تازهٔربات صفر؛پنجissued آنcohort همگیexternal هستند. eligible،بیشینه وclearance نامعلوم‌اند. STOP/consent/RSA/profile وکلیدها محفوظ‌اند؛قابلیت وinstaller خصوصی درGit/public نیستند.

<!-- Earlier dated checkpoints preserved below. -->

<!--schema:2.0.0-->
<!--agent:codex-robot-forwarder-stability-20261120-->
<!--timestamp:2026-11-20T22:26:41.786282+00:00-->

# فورواردر ۲.۱.۹، کد ۱۲ — پذیرش نهایی سورس و APK

ساخت نهایی ۲۰۳ ورودی ثابت دارد: ۶۱۲ آزمون JVM قبول، سه loopback اختیاری اجرا نشده و چهار lint هرکدام صفر خطا/۸۲ هشدار دارند. هر دو APK عمومی nondebuggable، بدون ریشهٔ مشترک یا asset نصب خصوصی و با signer نگه‌داشته‌شدهٔ ۲.۱.۸ تأیید شدند. بازیابی لینک پذیرفته‌شده، مالکیت نسل و STOP در هشت کنترل مستقل قبول شد. backend جداگانه ۱۹۴ آزمون در اجرای تازه/۲۵ ورودی ثابت دارد؛ این شاهد تحویل OTP به BarPro نیست.

گام بعدی: انتشار فقط main و دارایی‌های دقیق v2.1.9 با کانال‌های نگه‌داشته‌شدهٔ optional update/minimum0؛ پس از cutover BarPro، ساخت خصوصی Hub از capability یک‌بارمصرف خارج Git. کلیدها، profile/RSA، STOP و رضایت قبلی حفظ می‌شوند. گوشی هنوز نسخهٔ جدید را نصب نکرده؛ نصب واقعی، SMS و صدور تازه شاهد مستقل می‌خواهند. تغییرات نامرتبط IDE/cache/Gradle JVM و staging محفوظ‌اند.

<!-- Earlier dated checkpoints preserved below. -->

<!--schema:2.0.0-->
<!--agent:codex-sms-publication-20261116-->

# هدف جاری

انتشار فورواردر ۲.۱.۸، کد نسخهٔ ۱۱، تکمیل شده است. این checkpoint شواهد نهایی انتشار عمومی SMS-Forwarder-Pro را ثبت می‌کند. tag نسخه به سورس 581a2865efbb7ee991d0a5a5ee71a982d2233a6a متصل است؛ commit مستندات بعدی ورودی‌های APK را تغییر نمی‌دهد.

## کارهای انجام‌شده

سورس و STATE با هم ثبت و به روش عادی push شدند. هر ۲۰۱ ورودی ساخت در درخت commit با فایل‌های ساخته‌شده برابر است. ۵۷۶ تست JVM، ساخت Release، نصب و ارتقای همان دو APK روی Android16 مالکیت‌دار و حفظ پروفایل و توقف قبلی در شواهد تاریخ‌دار ثبت شده‌اند. مرور native Codex Security 54e041df-bfcd-4a02-9459-dca550090864 مهر و خوانده شد: ۲۱ سطح بررسی، بدون یافتهٔ قابل گزارش و بدون deferred؛ یک مرورگر ترتیبی.

انتشار عمومی v2.1.8 در 2026-11-16T16:04:41Z انجام و در 16:09:44Z خوانده شد. ده دارایی از هر دو مسیر tag/latest با HTTP200 و بایت دقیق تأیید شدند؛ هر هشت سند امضاشده و هر دو checksum معتبرند. یک TLS timeout اولیه برای latest-Hub پیش از HTTP در رسید حفظ شد و بازتلاش فقط همان درخواست قبول شد. چهار کانال نسخهٔ ۱۱ با کلید نگه‌داشته‌شده امضا و چهار سند دستکاری‌شده رد شدند؛ update اختیاری و minimum صفر است.

## فایل‌های تغییریافته

سورس، تست‌ها و version properties مهرشده در commit سورس حفظ شدند. AGENTS، CHANGELOG، README، راهنمای نصب فارسی، گزارش هدف/شواهد، ExecPlan، STATE و metadata عمومی انتشار برای ثبت نتیجه تکمیل شدند. VERIFICATION و SOURCE_INPUTS مخزن با دارایی عمومی متناظر برابرند. APK، کلیدها، تنظیمات محافظت‌شده و پروفایل‌ها تغییر نکردند.

## تسک دقیق بعدی

دامنهٔ انتشار SMS این نشست تکمیل است. push پایانی مستندات و تأیید برابری HEAD با origin/main، سپس بستن قفل مالکیت همین نشست انجام می‌شود. عملیات BarPro، نصب روی گوشی واقعی و پیامک واقعی به شواهد نشست اصلی مربوط‌اند. PostgreSQL مرور OTP روی 57112 طبق درخواست نشست اصلی نگه داشته شده و این نشست آن را خاموش نمی‌کند.

## تصمیمات و نکات حساس

منبع انتشار همان سورس ۲۰۱ فایلِ APK است؛ tag به commit مستندات بعدی منتقل نمی‌شود. همهٔ دارایی‌ها از فهرست صریح ده فایل منتشر شدند. کلید، توکن، قابلیت نصب خصوصی، پروفایل هاب و لاگ خام عمومی نشده‌اند و هیچ تنظیم پایدار کاربر تغییر نکرده است. ورودی شماره درخواست هویت است؛ نخستین فعال‌سازی به اثبات واقعی سیم‌کارت و هاب نیاز دارد. بازیابی پس‌زمینه فقط درخواست ذخیره‌شده را ادامه می‌دهد و توقف و رضایت قبلی را حفظ می‌کند. شواهد در RELEASE_2_1_8.fa.md و releases/v2.1.8/PUBLICATION.json ثبت شده‌اند.
