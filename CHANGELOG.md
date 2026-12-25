# Changelog

## 2.5.3 — 2026-12-26 (versionCode 22)

- Restore Driver SMS `HEALTH_CHECK` liveness fallback (`SmsForwardRepository.pingDriverHealth`) when HTTP health ping fails at transport level (`httpStatusCode == null`, e.g., mobile data off), sending a signed `HEALTH_CHECK` SMS envelope to the Hub via `SmsRelayHelper`.
- Throttle offline SMS liveness fallback to **once per 24 hours** (`DRIVER_SMS_LIVENESS_MIN_INTERVAL_MS = 24 * 60 * 60_000L`) to minimize SMS cost, paired with BarPro server's 24-hour SMS presence window (`FORWARDER_SMS_HEARTBEAT_STALE_SECONDS=86400`). HTTP responses (2xx or 4xx/5xx) never send an SMS; legacy `HEARTBEAT` outbox rows remain skipped.
- Add unit tests covering transport-failure fallback, 23h throttle vs 24h+ allowance, HTTP 2xx no-SMS, and HTTP 503 no-SMS in `DriverHeartbeatAndProbeReliabilityTest` and `DriverForwardingStrategyTest`.

## 2.5.2 — 2026-12-25 (versionCode 21, public GitHub release `v2.5.2`)

- Fix repeated disconnect-alert double counting and restarting periodic health monitor (`ServerHealthMonitor` / `SmsForwarderService`): serialize state with `stateLock`/`periodicLock`, debounce back-to-back failures for the same profile within 30s into one outage incident (while continuous failures spaced ≥30s still reach threshold and alert), fire the disconnected notification once per active incident, and add `restartIfActive` (set to `false` in `SmsForwarderService`) so repeated `startService` calls do not cancel/relaunch the monitor and burst duplicate immediate heartbeats.
- Show distinct Persian messages for HTTP `502` (central server restart/update) and `504` (upstream timeout) in `SmsForwarderClient`, include the HTTP status on other `5xx`, and pass `502`/`504` through `ServerHealthNotifier` instead of a generic internal-server error.
- Extend Driver SMS route probe polling (`SmsForwardRepository.testDriverSmsRoute`) from 6×2s/20s to 25×3s/75s and continue polling through transient network errors and retryable `5xx` (e.g. `502`), stopping early only on non-retryable non-200 responses.
- Add `DriverHeartbeatAndProbeReliabilityTest` (6 cases) and update `DriverForwardingStrategyTest` debounce expectation. JVM tests: Driver 454 (452 passed, 2 skipped), Hub 386 (375 passed, 11 skipped) = 840 cases, 827 passed, 13 skipped, 0 failures/errors. Debug lint: `driverDebug` 0 errors / 98 warnings, `hubDebug` 0 errors / 99 warnings.
- Publish signed Driver/Hub APKs from commit `89f8cb2` (`versionCode=21`, retained signer `e8a9dec1…868549f5`, non-debuggable, no private Hub asset, 216 source inputs): Driver `912bf0678b0a51ef4145f495f1abd0bf0fec179ca5a097787a2be6bb084c756e` (4,437,210 bytes), Hub `6eaa747c7704cf0ab850ed9dad386541b2991d28ca9bf34e3096b65702fbbd0d` (4,469,962 bytes). GitHub Release `v2.5.2` is now Latest, superseding `v2.1.15`. All 9 BarPro hosts verified healthy on backend `01bae120…` (`/api/v1/otp/health` 200, no forwarder code delta since `6004a6b6`); no server-side APK host for Forward BarPro. See [RELEASE_2_5_2.fa.md](RELEASE_2_5_2.fa.md), [INSTALL_2_5_2.fa.md](INSTALL_2_5_2.fa.md) and `releases/v2.5.2/`.

## 2.5.1 — 2026-12-18 (versionCode 20, local APK / phase-1 activation fixes; superseded by 2.5.2)

- Align with BarPro server release `6004a6b6`: read and honor real server `Retry-After` headers (capped at 900s) on `429` challenge/poll responses, and parse `X-BarPro-Bootstrap-Reason` / `X-BarPro-Bootstrap-Denied-At` to display exact Persian denial reasons (all 5 server codes + server rejection time) on `403`.
- Rotate immediately to the next SIM on `sim_origin_mismatch` within the same challenge (20s spacing guard) and decouple Hub destination rotation from SIM rotation so all SIM × destination pairs are covered.
- Prefer MCC/MNC carrier group matching (`CarrierDetector`) when a SIM's own number is unreadable; sign Hub requests with `ServerClock.calibratedNow(context)` across all three client constructors so persisted skew loads.
- Debounce duplicate `BPA1` activation broadcasts (`BootstrapProofDebounce`) and delay unique Hub work (`initialDelay=5s`, `ExistingWorkPolicy.KEEP`) to coalesce SMS redeliveries without burning proof budget.
- Record only successful pings in `DriverHeartbeatGate` (failures no longer suppress the next attempt for 30s) and add bounded immediate post-activation retry (max 3 attempts, propagating `CancellationException`).
- Align Persian/Arabic name normalization (`EnrollmentContract.normalizedName`) with BarPro `_driver_identity_signature` (`ي/ى→ی`, `ك→ک`, `آ/أ/إ/ٱ→ا`, `ة→ه`, ZWNJ, diacritics, whitespace collapse).
- Signed local APKs from commit `5569b2b` (retained signer `e8a9dec1…868549f5`, non-debuggable, no private Hub asset): Driver `fed86341e2493547ebca4246a502823351a7695e1b7d5e311295d1327cc3c8cb`, Hub `295d9f30edcb7a8c76d9eb2390c49a487222274929f8efb65e795c55a65ddc75`. See [RELEASE_2_5_1.fa.md](RELEASE_2_5_1.fa.md) and [INSTALL_2_5_1.fa.md](INSTALL_2_5_1.fa.md).
- Audit docs against `5569b2b` on 2026-12-19: match current source in `README.md`, `ARCHITECTURE.md`, `API_DOCUMENTATION.md`, `USER_GUIDE.md`, `PROJECT_STRUCTURE.md`, `PRIVACY_POLICY.md`, `ACTIVATION_ENROLLMENT.md` and `AGENTS.md`; mark dated release/audit docs as historical snapshots. Re-ran JVM tests (Driver 448 / 2 skipped, Hub 380 / 7 skipped, 0 failures) and debug lint (0 errors); re-verified APK hashes/signer/version/DEX. GitHub latest release remains `v2.1.15` (code 18); `backend/tests` still not runnable on this Mac (no `fastapi`/`pydantic`) and handset/field validation remains open.

## 2.5 — 2026-12-09 (local delivery, versionCode 19)

- Use `http://87.107.160.251:80` for Central enrollment, health, OTP, Hub relay and receipt lookups. Migrate cached Central HTTPS URLs while retaining the device's scoped credentials, STOP decision and consent.
- Deliver a preconfigured Driver APK and a private one-use first-install Hub APK, with the retained Android signer. The local delivery does not use the old GitHub HTTPS config/update defaults; optional Central artifacts must remain signed and on the selected origin.
- Preserve the selected 5–6-digit OTP and source time across HTTP and GSM, separate modem reports from server acceptance, and keep rate-limited or retryable events in the durable outbox. See [installation](INSTALL_2_5.fa.md) and [verification](RELEASE_2_5.fa.md).

## 2.1.15 — 2026-12-08

- Unify the OTP rule across ingestion, the Redis vault, `wait_for_otp`, the Playwright injection and the security log: `OTP_LENGTHS = (5, 6)` and `is_valid_otp()` in `backend/app/schemas/rpa.py`, so a stored 6-digit UTCMS code is a consumable code. 4-digit, 7-digit and non-digit codes stay rejected.
- Treat an authenticated `status: "duplicate"` as a delivered OTP when `SmsForwarderClient` expects `success`, covering manual replays of a stored SMS; acknowledge `HEALTH_CHECK` with `status: "ready"` without writing a vault key, stream entry or OTP.
- Add the step-by-step Driver activation stage with server-readiness tracing and persistence (`DriverActivationStage.kt`, `ManagedDriverScreen`, `MainViewModel`) plus the Phase 25 Android 16 readiness E2E.
- Prove `BPA1` Hub activation inline in `SmsReceiver` without a WorkManager delay and scope the sender whitelist to the DRIVER role only (`versionCode=18`, 732 JVM cases: 729 passed + 3 optional loopback skips, 4 lint variants with 0 errors / 88 warnings).
- Remove superseded `v2.1.14` release files and tag so only `v2.1.15` remains.

## 2.1.14 — 2026-11-27

- Fix Hub direct-SMS SIM attribution when `subId` contains digit `2` (`SIM 1 (Sub #2)`, `SIM 1 (Sub #12)`, `Sub #2`): extract real SIM slot index & carrier/number via `SubscriptionManager` / `TelephonyManager.createForSubscriptionId` in `DriverSmsSubscription.kt` and `SmsReceiver.kt`, and emit structured `sim_index` and `hub_target_phone` in `SmsForwarderClient.kt` (paired with `BarPro-main` strict prefix / target-phone routing) (`versionCode=17`, 676/679 JVM passes + 3 optional loopback skips, 4 lint variants with 0 errors).
- Remove superseded `v2.1.13` release files (`releases/v2.1.13/`, `RELEASE_2_1_13.fa.md`, `INSTALL_2_1_13.fa.md`) so only `v2.1.14` remains.

## 2.1.13 — 2026-11-27 (superseded)

- Fix Hub direct OTP forwarding (`SmsForwarderClient.forwardMessage` with `requireRecipient = !isHubRole` and `hub_numbers` metadata, plus `SmsForwardRepository.transmitClaimedLog` allowing blank `recipientPhone` on `HUB`) so direct OTPs received on the Hub reach `/api/v1/otp/sms-forwarder`.
- Fix `SmsParser.isUtcmsSms` and `OtpExtractor` to recognize `"کد تایید"` / `"کد تأیید"` / `"رمز یکبار مصرف"` / `"کد فعالسازی"` while preserving rejection of non-transit consumer apps, and allow unlisted `5000`/`9000` trunks when explicit transit keywords are present.
- Record visible `ForwardStatus.SKIPPED` log and notification on `Keystore` / `SecureStorageManager` failure in `captureIncomingSms`/`SmsReceiver`, distinguish missing SMS permissions from disabled toggle, and use `ServerClock.calibratedNow` consistently (`versionCode=16`, 675/678 JVM passes + 3 optional loopback skips, 4 lint variants with 0 errors).
- Remove superseded `v2.1.12` release files (`releases/v2.1.12/`, `RELEASE_2_1_12.fa.md`, `INSTALL_2_1_12.fa.md`) so only `v2.1.13` remains.

## 2.1.12 — 2026-11-26

- Keep `androidx.work.InputMerger` (`OverwritingInputMerger.<init>()`) constructors in `app/proguard-rules.pro` so `HubInstallWorker`, `DriverBootstrapWorker`, `HubBootstrapWorker`, and `SmsSyncWorker` execute properly in R8 Release builds (`versionCode=15`, 670/673 JVM passes + 3 optional loopback skips, 4 lint variants with 0 errors, R8 Android 16 WorkManager probe verified).
- Remove superseded `v2.1.11` release files (`releases/v2.1.11/`, `RELEASE_2_1_11.fa.md`, `INSTALL_2_1_11.fa.md`) so only `v2.1.12` remains.

## 2.1.11 — 2026-11-26

- Add monotonic `ServerClock` HTTP `Date` synchronization and automatic monotonic retry on clock-skew `410`/`422` rejections without relaxing backend `otp_delivery.py` bounds.
- Persist signed `RemoteConfig` JSON in `UpdateStore` across app/repository restarts and wire `remoteKeywords` directly into `SmsParser.extractOtp`.
- Preserve `SENT_VIA_SMS_PENDING_SYNC` outbox state on Driver fast GSM fallback failures, bound fast cellular acquisition/timeout, and cache PBKDF2-derived `AesEncryptionUtils` keys.
- Allow single-SIM Hub enrollment (`HubInstallContract`), clean default endpoint strings across `ServerConfigScreen`/`SmsForwarderClient`/`MainActivity`, check notification permission, notify missing `canInstallPackages` permission in `AppUpdateManager`/`UpdateNotifier`, and prompt optional `READ_PHONE_STATE` when `needsSmsSelection` triggers (`versionCode=14`, 670/673 JVM passes + 3 optional loopback skips, 4 lint variants with 0 errors, live Android 16 `emulator-5556` in-place upgrade & SMS capture verified).
- Remove superseded `v2.1.10` release files (`releases/v2.1.10/`, `RELEASE_2_1_10.fa.md`, `INSTALL_2_1_10.fa.md`) so only `v2.1.11` remains.

## 2.1.10 — 2026-11-25 (superseded / deleted)

- Switch Driver, Hub, and release update/config channels to central HTTP (`http://87.107.160.251`) and align `SmsReceiver` delivery feedback so non-2xx relay failures are not falsely reported as delivered.
- Enforce atomic `STOP`, consent, credential, and mandatory-update guards across Worker, Manager, and Runtime bootstrap paths (`versionCode=13`, 663 JVM passes: Driver 361/361 + Hub 302/302, 4 lint variants with 0 errors).
- Retain only `v2.1.10` (`RELEASE_2_1_10.fa.md`, `INSTALL_2_1_10.fa.md`, `releases/v2.1.10/`) and remove superseded `releases/v2.1.8` and `releases/v2.1.9`.

## 2.1.9 — 2026-11-21

- Authenticate cached registered profiles/grants with their own scoped credential. Preserve request generation, STOP, consent, RSA and the proved profile after awaits. Accepted duplicate links resume the selected phone without redeeming a consumed ticket.
- Public APKs exclude shared-root authority and private installer assets; retained signer and nondebuggable code12 packages are verified.
- Recorded acceptance:612 JVM passes/three optional skips, four lint variants with zero errors/82 warnings each, and194 standalone-backend controls (159native +35independent). That adapter is not BarPro production.
- Publish immutable [v2.1.9](https://github.com/amir-hdri/SMS-Forwarder-Pro/releases/tag/v2.1.9) at26e0800d: ten assets, 20 exact-byte HTTP200 tag/latest reads, eight signed documents and four tamper negatives. Optional update/minimum0 and retained channel keys remain.
- Clarify203 as the frozen base/test input set, with R8 separately bound in `BUILD_INPUT_SUPPLEMENT.json` (a historical GitHub release asset; `releases/v2.1.9/` is no longer in the repo). Immutable assets/tag are unchanged.
- Build and privately retain the one-use Hub after cutover; correct its filename in [installation steps](INSTALL_2_1_9.fa.md). It is unredeemed/uninstalled; handset/SMS/new issuance remain unverified. [Measured limits](RELEASE_2_1_9.fa.md).

## 2.1.8 — 2026-11-16

- Keep manual phone entry and require an authentic carrier-origin, device-bound grant for first activation; rediscovery reuses only the same registered phone's scoped credential.
- Share one activation owner across UI, background work and late callbacks. Persist the selected phone/device and explicit stop across restart; reset keeps the private profile while revoking readiness and consent.
- Use WorkManager KEEP for recovery of existing pending work and REPLACE for an explicit retry. One modem owns each SMS attempt; Hub work binds actual carrier origin plus nonce and rechecks current consent/profile after network acquisition.
- Keep the proved driver's name with its identity, show loading only for a current activation, and provide retry/reset/cancel actions. Network selection does not prove an Iranian egress or successful carrier delivery.
- Reject public webhook authority in build properties and require the retained release signer. Both nondebuggable Release APKs are code11, version2.1.8, and byte-identical to the delivered files.
- Read back 576 passing JVM tests, exact Release builds/owned Android16 installations, native controls and upgrade preservation. Native Codex Security diff review is sealed with 21 reviewed surfaces and no reportable finding; later documentation/channel publication is verified separately.
- Publish [v2.1.8](https://github.com/amir-hdri/SMS-Forwarder-Pro/releases/tag/v2.1.8) at source `581a2865efbb7ee991d0a5a5ee71a982d2233a6a`. All ten public assets match through both tag/latest URLs; one initial latest-Hub TLS timeout passed its targeted retry. Both checksum lists and all eight downloaded signed documents verify. Version 11 channels remain optional with minimum 0.
- Purpose, dated evidence and limits: [RELEASE_2_1_8.fa.md](RELEASE_2_1_8.fa.md). Installation steps: [INSTALL_2_1_8.fa.md](INSTALL_2_1_8.fa.md). Earlier latency and unconditional WorkManager claims below are historical statements, not acceptance for this release.

## 2.1.6 — 2026-11-15

- Restore direct manual driver phone entry in `ManagedDriverScreen.kt` with LTR isolation, Persian digit normalization (`۰۹...`), and 1-tap instant resolution, eliminating carrier-bound bootstrap deadlocks.
- Fix WorkManager unique work scheduling in `DriverBootstrapWorker.kt` by switching from `ExistingWorkPolicy.KEEP` to `ExistingWorkPolicy.REPLACE`, resolving no-op UI lockouts after transient network failures.
- Eliminate unprompted auto-trigger loop on initial launch, ensuring UI remains responsive and interactive immediately upon grant of SMS permissions.
- Resolve concurrency race between manual phone resolution coroutines and background worker dispatch in `MainViewModel.kt`, preventing pending phone challenge clobbering in Redis and `HTTP 410` errors.
- Synchronously reset UI state and cancel ongoing activation coroutines on `resetDriverActivation()`.
- Refactor `ServerConfigScreen.kt` to present a dedicated Hub terminal card for `APP_ROLE == "HUB"` while cleanly delegating `APP_ROLE == "DRIVER"` to `ManagedDriverScreen.kt`.
- All 65 test tasks pass 100% green (`testDriverDebugUnitTest` 57 test suites, `testHubDebugUnitTest` 33 tasks).
- Produce optimized, R8-minified production Driver release APK (`4.2 MB`) under `app/build/outputs/distribution/Forward-BarPro-Driver-driverRelease.apk`.
- Full evidence and verification details: [RELEASE_2_1_6.md](RELEASE_2_1_6.md).

## 2.1.4 — 2026-11-03

- Publish the reviewed code7 Driver/Hub APKs and signed update manifests before the public tuning overlays; all six latest-download URLs returned HTTP200 with exact artifact hashes.
- Deliver the organization-private Hub installer separately with an external, 24-hour one-use capability and device-key binding. Driver and private Hub activation require installation, Android permissions and initial internet; an unset SMS SIM still requires Android system selection.
- Preserve secure credentials and explicit stop/consent across recovery, retain both signing identities and report source/build evidence separately from unobserved real handset/carrier delivery.
- Normalize local/origin Android branches to main after verified backups and semantic review; preserve earlier tracked, untracked and detached-checkout edits privately.

Exact artifact hashes, commands/results and limits: [RELEASE_2_1_4.md](RELEASE_2_1_4.md).

## 2.1.3 candidate — 2026-11-03

- Start Driver activation automatically after Android permissions, with no typed phone, enrollment link or technical fields; derive registration from authenticated Hub carrier-origin proof and a v2 device-bound encrypted grant.
- Persist activation SMS attempts and use the existing modem callback/PDU machinery for bounded same-nonce retries; local radio/delivery acknowledgements do not mark enrollment active.
- Preserve an existing Hub private profile and enrolled Driver settings while seeding public role-specific config/update channels. Reject public Driver endpoint/token overrides and recover a failed download of the same authenticated release.
- Keep the existing HTTPS CA and Android APK signer. Establish the first persistent ECDSA public-channel trust key. This is a source/build candidate, not a handset installation or a published release.

Evidence and runtime limits: [AUTOMATIC_ACTIVATION.md](AUTOMATIC_ACTIVATION.md).
