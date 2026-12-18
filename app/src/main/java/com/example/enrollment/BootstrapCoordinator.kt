package com.example.enrollment

import com.example.utils.CarrierDetector
import com.example.utils.SmsParser
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import org.json.JSONObject
import org.json.JSONArray

class BootstrapNeedsPermissions : IllegalStateException("برای تأیید سیم‌کارت، مجوزهای دریافت و ارسال پیامک را تأیید کنید.")
class BootstrapPending : IllegalStateException("در انتظار تأیید واقعی هاب؛ برنامه خودکار ادامه می‌دهد.")

sealed interface BootstrapEvent {
    data class ChallengeStarted(val expiresAtMs: Long) : BootstrapEvent
    data class SmsDispatched(val atMs: Long) : BootstrapEvent
    data class Throttled(val untilMs: Long) : BootstrapEvent
    data class TransientFailure(val message: String?) : BootstrapEvent
    data class GrantReceived(val atMs: Long) : BootstrapEvent
}

/** One key-bound challenge survives restart; modem/proof deadlines govern bounded retransmission. */
class BootstrapCoordinator(
    private val server: HttpUrl,
    private val key: DeviceBootstrapKey,
    private val challenge: suspend (String, String, String) -> JSONObject,
    private val poll: suspend (String, String, String) -> JSONObject,
    private val stage: (String?) -> Unit,
    private val loadStage: () -> String?,
    private val permissionsGranted: () -> Boolean,
    private val sendSms: (String, String, String) -> Boolean,
    private val forceSendSms: ((String, String, String) -> Boolean)? = null,
    private val progress: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: suspend () -> Unit = { delay(3_000) },
    private val throttlePause: suspend () -> Unit = { delay(THROTTLE_RETRY_MS) },
    private val smsState: ((String) -> BootstrapSmsDispatch.State?)? = null,
    private val onEvent: (BootstrapEvent) -> Unit = {}
) {
    private val mutex = Mutex()

    /** Server-provided Retry-After wins; the fixed window is only the fallback. */
    private fun throttleWaitMs(error: BootstrapHttpException): Long =
        ((error.retryAfterSeconds ?: (THROTTLE_RETRY_MS / 1000L)) * 1000L).coerceIn(5_000L, 900_000L)

    suspend fun start(phone: String, deviceId: String): EnrollmentCredentials = mutex.withLock {
        val normalized = SmsParser.normalizePhoneNumber(phone)
        require(normalized.isEmpty() || normalized.matches(Regex("09[0-9]{9}")))
        require(deviceId.matches(Regex("[A-Za-z0-9_-]{8,128}")))
        val existing = loadStage()?.let(::JSONObject)?.takeIf {
            it.optString("phone") == normalized && it.optString("device_id") == deviceId
        }
        val pending = existing?.takeIf {
            it.optLong("expires_at", Long.MAX_VALUE) > now()
        } ?: JSONObject().put("phone", normalized).put("device_id", deviceId).apply {
            existing?.optString("requested_name", "")?.takeIf { it.isNotBlank() }?.let { put("requested_name", it) }
            existing?.optString("accepted_link_sha256", "")?.takeIf { it.isNotBlank() }?.let { put("accepted_link_sha256", it) }
        }
        stage(pending.toString())
        if (!permissionsGranted()) throw BootstrapNeedsPermissions()
        val publicKey = key.publicKey()
        if (!pending.has("nonce")) {
            val preChallengeThrottle = pending.optLong("throttled_until", 0L)
            if (now() < preChallengeThrottle) {
                onEvent(BootstrapEvent.Throttled(preChallengeThrottle))
                progress("سرور موقتاً درخواست‌ها را محدود کرده؛ همین تلاش پس از پایان وقفه ادامه می‌یابد.")
                throttlePause()
                if (now() < preChallengeThrottle) throw BootstrapPending()
            }
            progress("در حال دریافت درخواست تأیید سیم‌کارت…")
            val response = try {
                challenge(normalized, deviceId, publicKey)
            } catch (error: BootstrapHttpException) {
                if (error.code == 429) {
                    val until = now() + throttleWaitMs(error)
                    pending.put("throttled_until", until)
                    stage(pending.toString())
                    onEvent(BootstrapEvent.Throttled(until))
                }
                throw error
            }
            val protocol = response.getString("protocol")
            require(protocol == if (normalized.isEmpty()) DeviceBootstrapKey.AUTOMATIC_PROTOCOL else DeviceBootstrapKey.PROTOCOL)
            val nonce = response.getString("nonce")
            require(nonce.matches(Regex("[A-Za-z0-9_-]{43}")))
            val ttl = response.getLong("expires_in")
            require(ttl in 1..900)
            fun hub(name: String): String = response.optString(name).also {
                require(it.isEmpty() || it.matches(Regex("09[0-9]{9}")))
            }
            val route = CarrierDetector.resolveRoute(normalized, hub("hub_phone_mci"), hub("hub_phone_irancell"))
            val destination = route.primaryNumber
            require(destination.matches(Regex("09[0-9]{9}")))
            val expiresAt = now() + ttl * 1000
            pending.put("nonce", nonce).put("expires_at", expiresAt).put("destination", destination)
                .put("public_key", publicKey).put("server", server.toString()).put("sent", false).put("protocol", protocol)
                .put("destinations", JSONArray(listOf(route.primaryNumber, route.failoverNumber).filter(String::isNotBlank).distinct()))
            stage(pending.toString())
            onEvent(BootstrapEvent.ChallengeStarted(expiresAt))
        } else {
            val expiresAt = pending.optLong("expires_at", 0L)
            if (expiresAt > 0L) onEvent(BootstrapEvent.ChallengeStarted(expiresAt))
        }
        require(pending.getString("public_key") == publicKey && pending.getString("server") == server.toString()) {
            "هویت امن دستگاه تغییر کرده؛ پس از پایان مهلت، فعال‌سازی را دوباره شروع کنید."
        }
        val nonce = pending.getString("nonce")
        val protocol = pending.optString("protocol", DeviceBootstrapKey.PROTOCOL)
        require(protocol == if (normalized.isEmpty()) DeviceBootstrapKey.AUTOMATIC_PROTOCOL else DeviceBootstrapKey.PROTOCOL)
        var rotatedForAttempt = -1
        suspend fun dispatchNow(attemptCount: Int, force: Boolean) {
            progress("در حال ارسال پیامک تأیید از سیم‌کارت انتخاب‌شده…")
            pending.put("sent", true); stage(pending.toString())
            val destinations = pending.optJSONArray("destinations")
            // Decouple the hub destination from the SIM rotation: the destination
            // changes only after every candidate SIM was tried once, so all
            // SIM x destination pairs are covered within the attempt budget.
            val subscriptionCount =
                (smsState?.invoke(nonce)?.subscriptionCount ?: 1).coerceAtLeast(1)
            val destination = if (destinations != null && destinations.length() > 0)
                destinations.getString((attemptCount / subscriptionCount) % destinations.length())
            else pending.getString("destination")
            val sender = if (force) (forceSendSms ?: sendSms) else sendSms
            val sent = try { sender(destination, nonce, normalized) }
            catch (error: Exception) {
                pending.put("sent", false); stage(pending.toString()); throw error
            }
            if (!sent) {
                pending.put("sent", false); stage(pending.toString())
                error("ارسال پیامک انجام نشد؛ سیم‌کارت و اعتبار پیامک را بررسی کنید.")
            }
            onEvent(BootstrapEvent.SmsDispatched(now()))
        }
        var consecutivePollNetworkErrors = 0
        var throttledUntil = pending.optLong("throttled_until", 0L)
        repeat(60) {
            if (now() >= pending.getLong("expires_at")) { stage(null); throw BootstrapHttpException(410) }
            if (now() < throttledUntil) {
                onEvent(BootstrapEvent.Throttled(throttledUntil))
                progress("سرور موقتاً درخواست‌ها را محدود کرده؛ همین تلاش پس از پایان وقفه ادامه می‌یابد.")
                throttlePause()
                return@repeat
            }
            val attempt = smsState?.invoke(nonce)
            // A throttle never authorizes another request or another SMS:
            // until the persisted window passes, this challenge only polls.
            val needsDispatch = now() >= throttledUntil && if (smsState == null) !pending.getBoolean("sent")
                else attempt == null || (now() >= attempt.retryAt && attempt.attempts < com.example.utils.SmsDispatch.MAX_ATTEMPTS)
            if (needsDispatch) dispatchNow(attempt?.attempts ?: 0, force = false)
            progress(attempt?.message ?: "در انتظار تأیید پیامک توسط هاب…")
            val grant = try {
                poll(nonce, deviceId, key.signature(nonce, deviceId, protocol)).also {
                    consecutivePollNetworkErrors = 0
                }
            } catch (error: BootstrapHttpException) {
                if (error.code == 410) stage(null)
                if (error.code == 429) {
                    // Keep this same challenge, device and SIM, wait out a
                    // bounded window and persist it, so a restart, a network
                    // drop or the next foreground resumes this attempt
                    // instead of starting another one or resending the SMS.
                    val waitMs = throttleWaitMs(error)
                    throttledUntil = now() + waitMs
                    pending.put("throttled_until", throttledUntil)
                    stage(pending.toString())
                    onEvent(BootstrapEvent.Throttled(throttledUntil))
                    progress("سرور موقتاً درخواست‌ها را محدود کرده؛ همین تلاش پس از ${waitMs / 1000} ثانیه ادامه می‌یابد.")
                    throttlePause()
                    return@repeat
                }
                if (error.code == 403 && error.reason == REASON_SIM_ORIGIN_MISMATCH) {
                    // The Hub proved a SMS from another SIM: this challenge can
                    // still succeed from the SIM that carries the entered number.
                    // Rotate immediately instead of aborting the activation.
                    val state = smsState?.invoke(nonce)
                    val attempts = state?.attempts ?: 0
                    val mayRotate = state != null &&
                        attempts < com.example.utils.SmsDispatch.MAX_ATTEMPTS &&
                        rotatedForAttempt != attempts &&
                        now() - state.attemptAt >= ROTATION_MIN_INTERVAL_MS
                    if (mayRotate) {
                        rotatedForAttempt = attempts
                        progress("پیامک تأیید از سیم‌کارت دیگری رسیده است؛ ارسال از سیم‌کارت دیگر همین تلاش تکرار می‌شود…")
                        try {
                            dispatchNow(attempts, force = true)
                        } catch (_: BootstrapSmsNotSent) {
                            throw error
                        }
                        pause()
                        return@repeat
                    }
                    if (state != null && attempts < com.example.utils.SmsDispatch.MAX_ATTEMPTS &&
                        rotatedForAttempt != attempts
                    ) {
                        // The Hub has not proved the latest SIM yet; keep polling it.
                        progress("در انتظار تأیید پیامک توسط هاب…")
                        pause()
                        return@repeat
                    }
                }
                throw error
            } catch (error: IOException) {
                consecutivePollNetworkErrors++
                onEvent(BootstrapEvent.TransientFailure(error.message))
                if (consecutivePollNetworkErrors >= MAX_CONSECUTIVE_POLL_IO_ERRORS) throw error
                progress("اختلال موقت ارتباط با سرور؛ در حال تلاش دوباره…")
                pause()
                return@repeat
            }
            if (grant.optString("status") == "granted") {
                require(grant.getString("protocol") == protocol)
                val credential = EnrollmentContract.parseCredentials(key.decrypt(grant, nonce, deviceId), server)
                require(normalized.isEmpty() || credential.driverPhone == normalized) { "پاسخ فعال‌سازی متعلق به این شماره نیست." }
                onEvent(BootstrapEvent.GrantReceived(now()))
                return@withLock credential
            }
            require(grant.optString("status") == "pending")
            pause()
        }
        throw BootstrapPending()
    }

    fun pendingPhone(): String? = loadStage()?.let { JSONObject(it).optString("phone").takeIf(String::isNotBlank) }

    companion object {
        private const val MAX_CONSECUTIVE_POLL_IO_ERRORS = 3
        // The server's own throttle window; the challenge's own deadline
        // still governs how long this same attempt may be resumed.
        internal const val THROTTLE_RETRY_MS = 60_000L
        internal const val REASON_SIM_ORIGIN_MISMATCH = "sim_origin_mismatch"
        private const val ROTATION_MIN_INTERVAL_MS = 20_000L
    }
}
