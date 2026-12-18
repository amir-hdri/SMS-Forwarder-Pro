package com.example.enrollment

import android.content.Context
import com.example.data.model.ForwardConfig
import com.example.network.ServerHealthState
import com.example.network.ServerHealthStatus
import com.example.network.driverHealthProfileId
import org.json.JSONObject

/** Observable Driver activation and readiness stages without exposing tokens, OTPs, or identifiers. */
enum class DriverActivationStage {
    UNOBSERVED,
    PENDING_HUB_PROOF,
    THROTTLED_OR_UNAVAILABLE,
    UNMATCHED_REGISTRATION,
    EXPLICIT_STOP,
    GRANT_WITHOUT_HEALTH,
    READY,
    STALE
}

data class DriverActivationTrace(
    val lastStage: DriverActivationStage = DriverActivationStage.UNOBSERVED,
    val lastFailureCategory: String? = null,
    val lastMessage: String? = null,
    val firstAttemptAtMs: Long? = null,
    val smsDispatchedAtMs: Long? = null,
    val grantAppliedAtMs: Long? = null,
    val firstHealthHandoffAtMs: Long? = null,
    val firstHealthReceiptAtMs: Long? = null,
    val lastHealthObservedAtMs: Long? = null,
    val throttledUntilMs: Long? = null,
    val retryDeadlineMs: Long? = null,
    val updatedAtMs: Long = 0L,
    val healthProfileId: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("last_stage", lastStage.name)
        lastFailureCategory?.let { put("last_failure_category", it) }
        lastMessage?.let { put("last_message", it) }
        firstAttemptAtMs?.let { put("first_attempt_at_ms", it) }
        smsDispatchedAtMs?.let { put("sms_dispatched_at_ms", it) }
        grantAppliedAtMs?.let { put("grant_applied_at_ms", it) }
        firstHealthHandoffAtMs?.let { put("first_health_handoff_at_ms", it) }
        firstHealthReceiptAtMs?.let { put("first_health_receipt_at_ms", it) }
        lastHealthObservedAtMs?.let { put("last_health_observed_at_ms", it) }
        healthProfileId?.let { put("health_profile_id", it) }
        throttledUntilMs?.let { put("throttled_until_ms", it) }
        retryDeadlineMs?.let { put("retry_deadline_ms", it) }
        put("updated_at_ms", updatedAtMs)
    }

    companion object {
        fun fromJson(raw: String?): DriverActivationTrace {
            if (raw.isNullOrBlank()) return DriverActivationTrace()
            return runCatching {
                val json = JSONObject(raw)
                val stage = runCatching {
                    DriverActivationStage.valueOf(json.optString("last_stage", DriverActivationStage.UNOBSERVED.name))
                }.getOrDefault(DriverActivationStage.UNOBSERVED)
                fun optLongOrNull(key: String): Long? =
                    if (json.has(key) && !json.isNull(key)) json.optLong(key).takeIf { it > 0L } else null
                DriverActivationTrace(
                    lastStage = stage,
                    lastFailureCategory = json.optString("last_failure_category").takeIf { it.isNotBlank() },
                    lastMessage = json.optString("last_message").takeIf { it.isNotBlank() },
                    firstAttemptAtMs = optLongOrNull("first_attempt_at_ms"),
                    smsDispatchedAtMs = optLongOrNull("sms_dispatched_at_ms"),
                    grantAppliedAtMs = optLongOrNull("grant_applied_at_ms"),
                    firstHealthHandoffAtMs = optLongOrNull("first_health_handoff_at_ms"),
                    firstHealthReceiptAtMs = optLongOrNull("first_health_receipt_at_ms"),
                    lastHealthObservedAtMs = optLongOrNull("last_health_observed_at_ms"),
                    throttledUntilMs = optLongOrNull("throttled_until_ms"),
                    retryDeadlineMs = optLongOrNull("retry_deadline_ms"),
                    updatedAtMs = json.optLong("updated_at_ms", 0L),
                    healthProfileId = json.optString("health_profile_id").takeIf { it.isNotBlank() }
                )
            }.getOrDefault(DriverActivationTrace())
        }
    }
}

data class DriverActivationSnapshot(
    val stage: DriverActivationStage = DriverActivationStage.UNOBSERVED,
    val title: String = "هنوز فعال‌سازی ثبت نشده است",
    val detail: String = "شماره موبایل راننده را وارد کنید یا از فعال‌سازی خودکار سیم‌کارت استفاده کنید؛ تا شروع کاربر درخواستی ارسال نمی‌شود.",
    val retryDeadlineMs: Long? = null,
    val throttledUntilMs: Long? = null,
    val firstAttemptAtMs: Long? = null,
    val smsDispatchedAtMs: Long? = null,
    val grantAppliedAtMs: Long? = null,
    val firstHealthHandoffAtMs: Long? = null,
    val firstHealthReceiptAtMs: Long? = null,
    val lastHealthObservedAtMs: Long? = null
)

internal class DriverActivationStageStore(
    private val context: Context,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun loadTrace(): DriverActivationTrace = DriverActivationTrace.fromJson(prefs.getString(KEY_TRACE, null))

    @Synchronized
    fun updateTrace(transform: (DriverActivationTrace) -> DriverActivationTrace): DriverActivationTrace {
        val current = loadTrace()
        val updated = transform(current).copy(updatedAtMs = now())
        prefs.edit().putString(KEY_TRACE, updated.toJson().toString()).commit()
        return updated
    }

    @Synchronized
    fun clearTrace() {
        prefs.edit().remove(KEY_TRACE).commit()
    }

    fun deriveSnapshot(
        config: ForwardConfig,
        healthState: ServerHealthState,
        enrollmentStatus: EnrollmentStatus,
        errorMessage: String? = null,
        progressMessage: String? = null,
        pendingBootstrapJson: String? = null,
        pendingEnrollmentJson: String? = null,
        smsAttemptState: BootstrapSmsDispatch.State? = null,
        activationStopped: Boolean = false
    ): DriverActivationSnapshot {
        val trace = loadTrace()
        val profileId = driverHealthProfileId(config)
        val currentHealth = healthState.takeIf { profileId != null && it.driverProfileId == profileId }
        val traceMatchesProfile = profileId != null && trace.healthProfileId == profileId
        val latestSuccess = maxOf(currentHealth?.lastSuccessTimestamp ?: 0L,
            trace.lastHealthObservedAtMs?.takeIf { traceMatchesProfile } ?: 0L)
        val moment = now()
        val pendingBootstrap = pendingBootstrapJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val bootstrapExpiresAt = pendingBootstrap?.optLong("expires_at", 0L)?.takeIf { it > 0L }
        val hasLiveChallenge = pendingBootstrap?.has("nonce") == true &&
            (bootstrapExpiresAt == null || bootstrapExpiresAt > moment)
        val throttledUntil = maxOf(
            pendingBootstrap?.optLong("throttled_until", 0L) ?: 0L,
            trace.throttledUntilMs ?: 0L
        ).takeIf { it > moment }
        val retryDeadline = bootstrapExpiresAt ?: trace.retryDeadlineMs
        val isEnrolled = config.driverPhone.isNotBlank() && config.setupCompleted

        fun snapshot(stage: DriverActivationStage, title: String, detail: String) = DriverActivationSnapshot(
            stage = stage,
            title = title,
            detail = detail,
            retryDeadlineMs = retryDeadline,
            throttledUntilMs = throttledUntil,
            firstAttemptAtMs = trace.firstAttemptAtMs,
            smsDispatchedAtMs = trace.smsDispatchedAtMs,
            grantAppliedAtMs = trace.grantAppliedAtMs,
            firstHealthHandoffAtMs = trace.firstHealthHandoffAtMs,
            firstHealthReceiptAtMs = trace.firstHealthReceiptAtMs?.takeIf { traceMatchesProfile },
            lastHealthObservedAtMs = latestSuccess.takeIf { it > 0L }
        )

        if (isEnrolled) {
            if (!config.isMasterEnabled || !config.userConsentGiven) {
                return snapshot(
                    DriverActivationStage.EXPLICIT_STOP,
                    "ارسال خودکار متوقف شده است",
                    "پروفایل خصوصی حفظ شده، اما ارسال پیامک به درخواست کاربر خاموش است و تا روشن شدن دوباره فعال نمی‌شود."
                )
            }
            if (currentHealth?.status == ServerHealthStatus.DISCONNECTED) {
                return snapshot(
                    DriverActivationStage.STALE,
                    "سلامت سرور در دسترس نیست",
                    currentHealth.lastErrorMessage ?: "آخرین بررسی سلامت با سرور ناموفق بود؛ بررسی بعدی وضعیت را به‌روزرسانی می‌کند."
                )
            }
            if (latestSuccess > 0L) {
                return if (moment - latestSuccess in 0 until HEARTBEAT_STALE_MS) {
                    snapshot(
                        DriverActivationStage.READY,
                        "فعال و آماده دریافت کد",
                        "مجوز اعمال شده و آخرین گزارش سلامت احراز هویت شده در سرور ثبت شده است."
                    )
                } else {
                    snapshot(
                        DriverActivationStage.STALE,
                        "گزارش سلامت قدیمی شده است",
                        "از آخرین تأیید سلامت بیش از ۲۰ دقیقه گذشته است؛ در حال نیاز به بررسی تازه سلامت."
                    )
                }
            }
            if (trace.healthProfileId == null && trace.lastHealthObservedAtMs != null) {
                return snapshot(DriverActivationStage.STALE, "گزارش سلامت نیاز به بررسی تازه دارد",
                    "گزارش نسخهٔ قبلی به پروفایل فعلی متصل نیست؛ وضعیت با بررسی بعدی به‌روز می‌شود.")
            }
            return snapshot(
                DriverActivationStage.GRANT_WITHOUT_HEALTH,
                "مجوز دریافت شد؛ در انتظار تأیید سلامت",
                "پروفایل راننده ذخیره شده است، اما هنوز هیچ رسید سلامت احراز هویت شده‌ای از سرور ثبت نشده است."
            )
        }

        if (pendingEnrollmentJson != null) {
            return snapshot(
                DriverActivationStage.GRANT_WITHOUT_HEALTH,
                "مجوز دریافت شد؛ در انتظار تکمیل",
                if (enrollmentStatus == EnrollmentStatus.NEEDS_PERMISSIONS) {
                    "مجوز رمزنگاری‌شده دریافت شده؛ برای تکمیل فعال‌سازی، مجوزهای پیامک را تأیید کنید."
                } else {
                    "مجوز رمزنگاری‌شده ذخیره شده و در انتظار تکمیل نصب و ثبت نخستین گزارش سلامت است."
                }
            )
        }

        if (activationStopped && trace.lastStage == DriverActivationStage.EXPLICIT_STOP) {
            return snapshot(
                DriverActivationStage.EXPLICIT_STOP,
                "فعال‌سازی به درخواست کاربر متوقف شد",
                "فرآیند فعال‌سازی متوقف شده است؛ هیچ چالش یا پیامک جدیدی بدون شروع دوباره ارسال نمی‌شود."
            )
        }

        if (throttledUntil != null) {
            return snapshot(
                DriverActivationStage.THROTTLED_OR_UNAVAILABLE,
                "محدودیت موقت سرور (در حال ادامه همان تلاش)",
                "سرور موقتاً درخواست‌ها را محدود کرده است؛ همین چالش و سیم‌کارت بدون ارسال پیامک تکراری از سر گرفته می‌شود."
            )
        }

        if (enrollmentStatus == EnrollmentStatus.FAILED &&
            trace.lastFailureCategory in setOf("unmatched_registration", "name_mismatch")
        ) {
            return snapshot(
                DriverActivationStage.UNMATCHED_REGISTRATION,
                "شماره یا نام با ناوگان مطابقت ندارد",
                errorMessage ?: trace.lastMessage ?: "شماره موبایل یا نام واردشده در ناوگان بارپرو تأیید نشد."
            )
        }

        if (enrollmentStatus == EnrollmentStatus.FAILED &&
            trace.lastFailureCategory in setOf("rate_limited", "network_unavailable")
        ) {
            return snapshot(
                DriverActivationStage.THROTTLED_OR_UNAVAILABLE,
                "اختلال موقت یا محدودیت سرور",
                errorMessage ?: trace.lastMessage ?: "ارتباط موقتاً برقرار نشد؛ برنامه با حفظ همین تلاش دوباره بررسی می‌کند."
            )
        }

        if (enrollmentStatus == EnrollmentStatus.ACTIVATING || (hasLiveChallenge && !activationStopped)) {
            val detail = progressMessage
                ?: smsAttemptState?.message
                ?: "چالش دستگاه ثبت شده و برنامه در انتظار تأیید پیامک توسط هاب و پاسخ سرور است."
            return snapshot(
                DriverActivationStage.PENDING_HUB_PROOF,
                "در انتظار تأیید پیامک توسط هاب",
                detail
            )
        }

        if (trace.lastFailureCategory in setOf("unmatched_registration", "name_mismatch") ||
            trace.lastStage == DriverActivationStage.UNMATCHED_REGISTRATION
        ) {
            return snapshot(
                DriverActivationStage.UNMATCHED_REGISTRATION,
                "شماره یا نام با ناوگان مطابقت ندارد",
                errorMessage ?: trace.lastMessage ?: "شماره موبایل یا نام واردشده در ناوگان بارپرو تأیید نشد."
            )
        }

        val rateLimitExpired = trace.lastFailureCategory == "rate_limited" &&
            pendingBootstrap == null &&
            trace.throttledUntilMs != null &&
            moment >= trace.throttledUntilMs

        if (!rateLimitExpired &&
            (trace.lastFailureCategory in setOf("rate_limited", "network_unavailable") ||
                trace.lastStage == DriverActivationStage.THROTTLED_OR_UNAVAILABLE)
        ) {
            return snapshot(
                DriverActivationStage.THROTTLED_OR_UNAVAILABLE,
                "اختلال موقت یا محدودیت سرور",
                errorMessage ?: trace.lastMessage ?: "در آخرین تلاش ارتباط با سرور برقرار نشد؛ می‌توانید ادامه دهید."
            )
        }

        if (enrollmentStatus == EnrollmentStatus.NEEDS_PERMISSIONS) {
            return snapshot(
                DriverActivationStage.PENDING_HUB_PROOF,
                "نیازمند تأیید مجوزهای پیامک",
                errorMessage ?: "برای ارسال پیامک تأیید سیم‌کارت به هاب، مجوزهای ضروری را تأیید کنید."
            )
        }

        if (enrollmentStatus == EnrollmentStatus.FAILED && errorMessage != null) {
            return snapshot(
                DriverActivationStage.THROTTLED_OR_UNAVAILABLE,
                "فعال‌سازی تکمیل نشد",
                errorMessage
            )
        }

        return snapshot(
            DriverActivationStage.UNOBSERVED,
            "هنوز فعال‌سازی ثبت نشده است",
            "شماره موبایل راننده را وارد کنید یا از فعال‌سازی خودکار سیم‌کارت استفاده کنید؛ تا شروع کاربر درخواستی ارسال نمی‌شود."
        )
    }

    companion object {
        private const val PREFS_NAME = "barpro_device_identity"
        private const val KEY_TRACE = "driver_activation_trace_v1"
        internal const val HEARTBEAT_STALE_MS = 1_200_000L

        internal fun sanitizeMessageForStage(message: String?): String? {
            if (message.isNullOrBlank()) return null
            // Strip any accidental phone digits or hex/base64url tokens before persisting stage prose.
            return message
                .replace(Regex("(?:\\+98|0)9[0-9]{9}"), "[phone]")
                .replace(Regex("[A-Za-z0-9_-]{32,}"), "[token]")
                .take(240)
        }
    }
}
