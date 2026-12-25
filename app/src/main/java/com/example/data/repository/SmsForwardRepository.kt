package com.example.data.repository

import android.content.Context
import android.os.SystemClock
import androidx.room.withTransaction
import com.example.crypto.AesEncryptionUtils
import com.example.crypto.SecureStorageManager
import com.example.data.local.AppDatabase
import com.example.data.model.FilterRule
import com.example.data.model.ForwardConfig
import com.example.data.model.ForwardFilterMode
import com.example.data.model.ForwardLog
import com.example.data.model.ForwardStatus
import com.example.enrollment.DriverActivationRuntime
import com.example.enrollment.EnrollmentContract
import com.example.network.HeartbeatResult
import com.example.network.ServerClock
import com.example.network.ServerHealthMonitor
import com.example.network.ServerHealthState
import com.example.network.SmsForwarderClient
import com.example.network.TransmissionResult
import com.example.network.driverHealthProfileId
import com.example.utils.CarrierDetector
import com.example.utils.DriverSmsSubscription
import com.example.utils.LogSanitizer
import com.example.utils.SmsDispatch
import com.example.utils.SmsParser
import com.example.utils.SmsRelayHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.example.network.BarProContract

data class OtpInquiryExecutionResult(
    val isSuccess: Boolean,
    val otpCode: String?,
    val matchedLog: ForwardLog?,
    val transmissionResult: TransmissionResult?,
    val message: String
)

/** Testable coalescing gate: only a successful ping suppresses duplicates for the window. */
internal class DriverHeartbeatGate {
    private var lastSuccess: Pair<ForwardConfig, Long>? = null

    @Synchronized
    fun isFresh(config: ForwardConfig, nowElapsedMs: Long): Boolean {
        val recent = lastSuccess ?: return false
        return recent.first == config && nowElapsedMs - recent.second < WINDOW_MS
    }

    @Synchronized
    fun record(config: ForwardConfig, success: Boolean, nowElapsedMs: Long) {
        if (success) lastSuccess = config to nowElapsedMs
    }

    companion object {
        const val WINDOW_MS = 30_000L
    }
}

internal enum class DriverSmsProbeResult { NOT_SENT, RECEIPT_UNCONFIRMED, CONFIRMED }

class SmsForwardRepository(
    private val database: AppDatabase,
    private val client: SmsForwarderClient = SmsForwarderClient(),
    private val appContext: Context? = null
) {
    private val deliveryLocks = com.example.utils.KeyedMutex<Long>()
    private val configAccessLock = Mutex()
    private val driverHeartbeatLock = Mutex()
    private val driverHeartbeatGate = DriverHeartbeatGate()
    @Volatile private var secureStorageBlocked = false

    private val secureStorage by lazy {
        appContext?.let { SecureStorageManager.getInstance(it) }
    }

    init {
        // Wire salt provider and persisted remote config overlay
        appContext?.let { ctx ->
            AesEncryptionUtils.saltProvider = { SecureStorageManager.getInstance(ctx).getOrCreateSalt() }
            runCatching { com.example.update.RemoteConfig.restoreSavedOverlay(ctx.applicationContext) }
        }
    }

    val allRules: Flow<List<FilterRule>> = database.filterRuleDao().getAllRules()
    val allLogs: Flow<List<ForwardLog>> = database.forwardLogDao().getAllLogs()

    val configFlow: Flow<ForwardConfig?> = database.forwardConfigDao().getConfigFlow().map {
        // Room's emission is an invalidation signal: pair current identity with current secrets.
        configAccessLock.withLock {
            database.forwardConfigDao().getConfig()?.let { restoreCheckedSecrets(it) }
        }
    }.flowOn(Dispatchers.IO)

    private fun restoreSecrets(config: ForwardConfig): ForwardConfig {
        val managed = com.example.network.ManagedTransport.configuration(config)
        val storage = secureStorage ?: return managed
        val secret = storage.getForwarderSecret().ifBlank {
            config.authHeaderValue.ifBlank { config.forwarderSecret }
        }
        val key = storage.getSecretEncryptionKey().ifBlank { config.secretEncryptionKey }
        return managed.copy(forwarderSecret = secret, authHeaderValue = secret, secretEncryptionKey = key)
    }

    private suspend fun stopForStorageFailure() {
        secureStorageBlocked = true
        // Only change stop/consent flags, never copy redacted UI defaults over fleet identity.
        try {
            database.forwardConfigDao().disableForStorageFailure()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Persisting secure-storage stop deferred: ${error.javaClass.simpleName}")
        }
        appContext?.let { context ->
            runCatching { com.example.service.HeartbeatAlarmManager.cancel(context) }
            runCatching { com.example.service.SmsForwarderService.stopService(context) }
        }
    }

    private suspend fun restoreCheckedSecrets(config: ForwardConfig): ForwardConfig {
        check(!secureStorageBlocked) { "Secure configuration requires validated recovery" }
        return try {
            restoreSecrets(config)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            stopForStorageFailure()
            throw error
        }
    }

    val serverHealthState: StateFlow<ServerHealthState> = ServerHealthMonitor.healthState

    val totalLogsCount: Flow<Int> = database.forwardLogDao().getTotalLogsCount()
    val successCount: Flow<Int> = database.forwardLogDao().getSuccessCount()
    val failedCount: Flow<Int> = database.forwardLogDao().getFailedCount()
    val skippedCount: Flow<Int> = database.forwardLogDao().getSkippedCount()
    val pendingCount: Flow<Int> = database.forwardLogDao().getPendingCount()
    val rulesCount: Flow<Int> = database.filterRuleDao().getRulesCount()

    suspend fun getConfig(): ForwardConfig = withContext(Dispatchers.IO) {
        configAccessLock.withLock { getClaimedConfig() }
    }

    /** Caller owns configAccessLock; public reads/writes must not reacquire its non-reentrant mutex. */
    private suspend fun getClaimedConfig(): ForwardConfig {
        val persisted = database.forwardConfigDao().getConfig() ?: com.example.network.ManagedTransport.initialConfiguration()
        val restored = restoreCheckedSecrets(persisted)
        // Migrate previous plaintext config fields into the Keystore-backed store.
        if (secureStorage != null && (persisted.forwarderSecret.isNotEmpty() ||
                persisted.authHeaderValue.isNotEmpty() || persisted.secretEncryptionKey.isNotEmpty())) {
            saveClaimedConfig(restored)
        }
        return restored
    }

    /** Patch the latest private profile in the same critical section as its read and secure save. */
    suspend fun updateConfig(patch: (ForwardConfig) -> ForwardConfig): ForwardConfig = withContext(Dispatchers.IO) {
        configAccessLock.withLock {
            val updated = patch(getClaimedConfig())
            saveClaimedConfig(updated)
            updated
        }
    }

    /** Serialize a synchronous installation decision with current configuration writers. */
    suspend fun <T> withCurrentConfig(action: (ForwardConfig) -> T): T = withContext(Dispatchers.IO) {
        configAccessLock.withLock { action(getClaimedConfig()) }
    }

    suspend fun saveConfig(config: ForwardConfig) = withContext(Dispatchers.IO) {
        configAccessLock.withLock {
            check(!secureStorageBlocked) { "Secure configuration requires validated recovery" }
            saveClaimedConfig(config)
        }
    }

    private suspend fun saveClaimedConfig(config: ForwardConfig) {
        try {
        val storage = secureStorage
        if (storage == null) {
            // Used only by repositories without an Android context (unit tests).
            database.forwardConfigDao().insertOrUpdate(config)
        } else {
            storage.saveForwarderSecret(BarProContract.token(config))
            storage.saveSecretEncryptionKey(config.secretEncryptionKey)
            database.forwardConfigDao().insertOrUpdate(config.copy(
                forwarderSecret = "", authHeaderValue = "", secretEncryptionKey = ""
            ))
        }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            stopForStorageFailure()
            throw error
        }
    }

    /** Validate both reads and durable writes; recovery never restores revoked consent. */
    suspend fun retrySecureStorage(): ForwardConfig = withContext(Dispatchers.IO) { configAccessLock.withLock {
        try {
            val persisted = database.forwardConfigDao().getConfig() ?: ForwardConfig()
            val restored = restoreSecrets(persisted)
            secureStorage?.let { storage ->
                storage.saveForwarderSecret(BarProContract.token(restored))
                storage.saveSecretEncryptionKey(restored.secretEncryptionKey)
                if (persisted.forwarderSecret.isNotEmpty() || persisted.authHeaderValue.isNotEmpty() ||
                    persisted.secretEncryptionKey.isNotEmpty()) {
                    database.forwardConfigDao().insertOrUpdate(restored.copy(
                        forwarderSecret = "", authHeaderValue = "", secretEncryptionKey = ""))
                }
            }
            secureStorageBlocked = false
            restored
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            stopForStorageFailure()
            throw error
        }
    } }

    private fun decryptOutbox(log: ForwardLog, config: ForwardConfig): String {
        val parts = requireNotNull(log.encryptedBody) { "Missing encrypted outbox" }.split(":")
        return if (parts.size == 3 && parts[0] == "v2") {
            val key = requireNotNull(secureStorage) { "Secure storage unavailable" }.getOrCreateOutboxKey()
            AesEncryptionUtils.decrypt(parts[1], parts[2], key)
        } else {
            require(parts.size == 2) { "Invalid encrypted outbox" }
            // Read existing v1 records only; new records never use a shared/default key.
            val key = config.secretEncryptionKey.ifBlank { "BarPro-Outbox-Key-2026" }
            AesEncryptionUtils.decrypt(parts[0], parts[1], key)
        }
    }

    suspend fun insertRule(rule: FilterRule) = withContext(Dispatchers.IO) {
        database.filterRuleDao().insertRule(rule)
    }

    suspend fun updateRule(rule: FilterRule) = withContext(Dispatchers.IO) {
        database.filterRuleDao().updateRule(rule)
    }

    suspend fun deleteRule(rule: FilterRule) = withContext(Dispatchers.IO) {
        database.filterRuleDao().deleteRule(rule)
    }

    suspend fun deleteRuleById(id: Long) = withContext(Dispatchers.IO) {
        database.filterRuleDao().deleteRuleById(id)
    }

    suspend fun clearLogs() = withContext(Dispatchers.IO) {
        database.forwardLogDao().clearAllLogs()
    }

    suspend fun deleteLog(log: ForwardLog) = withContext(Dispatchers.IO) {
        database.forwardLogDao().deleteLog(log)
    }

    suspend fun checkServerHealth(context: Context): ServerHealthState {
        if (com.example.BuildConfig.APP_ROLE == "DRIVER") {
            return performAuthenticatedDriverHealthCheck(context)
        }
        val config = getConfig()
        if (!routineTrafficAllowed(context, config)) return serverHealthState.value
        val timestamp = System.currentTimeMillis()
        requireTransmissionAuthority(config, timestamp)
        ServerHealthMonitor.performHealthPing(context, config, client, guardedHttpClient(config, timestamp))
        return serverHealthState.value
    }

    /** Send an authenticated HTTP health check with current permission flags on DRIVER, using cellular egress when VPN is active. */
    suspend fun performAuthenticatedDriverHealthCheck(context: Context): ServerHealthState = withContext(Dispatchers.IO) {
        pingDriverHealth(context, getConfig())
        serverHealthState.value
    }

    private suspend fun pingDriverHealth(context: Context, config: ForwardConfig): TransmissionResult {
        if (!routineTrafficAllowed(context, config)) {
            return TransmissionResult(false, null, null, "ارسال پیامک غیرفعال است یا مجوزهای لازم داده نشده است.", "", false, 0)
        }
        BarProContract.configurationError(config)?.let {
            return TransmissionResult(false, null, null, it, "", false, 0)
        }
        val timestamp = ServerClock.calibratedNow(context)
        requireTransmissionAuthority(config, timestamp)
        val guarded = guardedHttpClient(config, timestamp)
        suspend fun ping(httpClient: okhttp3.OkHttpClient): TransmissionResult =
            ServerHealthMonitor.performHealthPing(context, config, client, httpClient) { result ->
                withTransmissionAuthority(config, timestamp) {
                    ServerHealthMonitor.recordHealthResult(context, config, result)
                }
            }
        val result = if (com.example.network.CellularEgress.isVpnActive(context)) {
            val egress = com.example.network.CellularEgress.acquire(context, timeoutMs = 4_000L)
            if (egress != null) {
                egress.use { session ->
                    requireTransmissionAuthority(config, timestamp)
                    val boundClient = session.bind(guarded).newBuilder()
                        .connectionPool(okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.MILLISECONDS))
                        .build()
                    ping(boundClient)
                }
            } else {
                ping(guarded)
            }
        } else {
            ping(guarded)
        }
        // No HTTP status at all means the device could not reach the network
        // (mobile data off / no route). Presence must not depend on IP data:
        // hand one throttled signed HEALTH_CHECK envelope to the modem for hub
        // relay. Responses with a status code prove IP connectivity exists and
        // never spend a paid SMS here.
        if (!result.isSuccess && result.httpStatusCode == null) {
            sendDriverSmsLiveness(context, config, timestamp)
        }
        return result
    }

    /**
     * Signed GSM liveness for when HTTP heartbeat is transport-dead. The hub
     * relays HEALTH_CHECK envelopes to the server gateway, which records
     * sms_health_check presence (valid for 24h on the server); throttled to
     * once per 24h so an offline driver spends at most one SMS per day.
     */
    private suspend fun sendDriverSmsLiveness(
        context: Context,
        config: ForwardConfig,
        timestamp: Long
    ): Boolean {
        val prefs = context.getSharedPreferences("barpro_driver_health", Context.MODE_PRIVATE)
        val previous = prefs.getLong("last_modem_dispatch_ms", 0)
        if (timestamp - previous in 0 until DRIVER_SMS_LIVENESS_MIN_INTERVAL_MS) return false
        val phone = com.example.utils.SmsParser.normalizePhoneNumber(config.driverPhone)
        if (!phone.matches(Regex("09[0-9]{9}"))) return false
        val hubs = com.example.enrollment.EnrollmentContract.hubNumbers(
            config,
            com.example.BuildConfig.DEFAULT_HUB_PHONE_MCI,
            com.example.BuildConfig.DEFAULT_HUB_PHONE_IRANCELL
        )
        val destination = com.example.utils.CarrierDetector.resolveRoute(
            phone, hubs.mci, hubs.irancell, context
        ).primaryNumber
        if (destination.isBlank()) return false
        val operation = currentCoroutineContext()
        val handedOff = com.example.utils.SmsRelayHelper.sendFallbackSms(
            context = context,
            destinationPhone = destination,
            driverId = config.driverId,
            driverPhone = phone,
            code = "HEALTH_CHECK",
            receivedTimestamp = timestamp,
            webhookSecret = BarProContract.token(config),
            subscriptionId = com.example.utils.DriverSmsSubscription.known(context, phone),
            beforeHandoff = {
                operation.ensureActive()
                if (DriverActivationRuntime.isActivationStopped(context)) {
                    throw CancellationException("Driver forwarding was stopped before SMS liveness handoff")
                }
            }
        )
        if (handedOff) {
            prefs.edit().putLong("last_modem_dispatch_ms", timestamp).apply()
        }
        return handedOff
    }

    /** One intentional modem submission. Only the read-only receipt lookup may repeat. */
    internal suspend fun testDriverSmsRoute(
        pollDelayMs: Long = DEFAULT_SMS_PROBE_POLL_DELAY_MS,
        maxPolls: Int = DEFAULT_SMS_PROBE_MAX_POLLS,
        totalTimeoutMs: Long = DEFAULT_SMS_PROBE_TIMEOUT_MS
    ): DriverSmsProbeResult = withContext(Dispatchers.IO) {
        val context = appContext ?: return@withContext DriverSmsProbeResult.NOT_SENT
        if (com.example.BuildConfig.APP_ROLE != "DRIVER") return@withContext DriverSmsProbeResult.NOT_SENT
        if (DriverActivationRuntime.isActivationStopped(context)) return@withContext DriverSmsProbeResult.NOT_SENT
        val timestamp = ServerClock.calibratedNow(context)
        val operation = currentCoroutineContext()
        val config = withCurrentConfig { current ->
            if (!current.setupCompleted || !routineTrafficAllowed(context, current) ||
                BarProContract.configurationError(current) != null) return@withCurrentConfig null

            val phone = SmsParser.normalizePhoneNumber(current.driverPhone)
            val hubs = EnrollmentContract.hubNumbers(current,
                com.example.BuildConfig.DEFAULT_HUB_PHONE_MCI, com.example.BuildConfig.DEFAULT_HUB_PHONE_IRANCELL)
            val destination = CarrierDetector.resolveRoute(phone, hubs.mci, hubs.irancell, context).primaryNumber
            val handedOff = SmsRelayHelper.sendFallbackSms(
                context = context, destinationPhone = destination, driverId = current.driverId,
                driverPhone = phone, code = "TEST", receivedTimestamp = timestamp,
                webhookSecret = BarProContract.token(current), subscriptionId = DriverSmsSubscription.known(context, phone),
                beforeHandoff = {
                    operation.ensureActive()
                    if (DriverActivationRuntime.isActivationStopped(context)) {
                        throw CancellationException("Driver forwarding was stopped before SMS handoff")
                    }
                }
            )
            current.takeIf { handedOff }
        } ?: return@withContext DriverSmsProbeResult.NOT_SENT

        val guarded = guardedHttpClient(config, timestamp)
        val confirmed = withTimeoutOrNull(totalTimeoutMs) {
            repeat(maxPolls) { attempt ->
                if (attempt > 0) delay(pollDelayMs)
                val receipt = client.checkSmsProbeReceipt(config, timestamp, clientOverride = guarded)
                if (receipt.isSuccess) {
                    requireTransmissionAuthority(config, timestamp)
                    return@withTimeoutOrNull true
                }
                if (receipt.httpStatusCode != null && receipt.httpStatusCode != 200 && !receipt.isRetryable) {
                    return@withTimeoutOrNull false
                }
            }
            false
        } == true
        if (confirmed) DriverSmsProbeResult.CONFIRMED else DriverSmsProbeResult.RECEIPT_UNCONFIRMED
    }

    suspend fun triggerTestDisconnectAlert(context: Context) = withContext(Dispatchers.IO) {
        val config = getConfig()
        ServerHealthMonitor.triggerTestAlert(context, config.endpointUrl)
    }

    suspend fun testEndpoint(
        url: String,
        authType: com.example.data.model.AuthType,
        authHeaderKey: String,
        authHeaderValue: String,
        isEncryptionEnabled: Boolean,
        secretKey: String,
        deviceIdentifier: String,
        allowCleartextTransport: Boolean = false,
        driverPhone: String = "",
        fallbackServerPhoneNumber: String = "",
        hubIrancellPhoneNumber: String = ""
    ): TransmissionResult {
        val result = client.testEndpoint(
            endpointUrl = url,
            authType = authType,
            authHeaderKey = authHeaderKey,
            authHeaderValue = authHeaderValue,
            isEncryptionEnabled = isEncryptionEnabled,
            secretKey = secretKey,
            deviceIdentifier = deviceIdentifier,
            allowCleartextTransport = allowCleartextTransport,
            driverPhone = driverPhone,
            fallbackServerPhoneNumber = fallbackServerPhoneNumber,
            hubIrancellPhoneNumber = hubIrancellPhoneNumber
        )

        if (result.isSuccess) {
            ServerHealthMonitor.recordSuccess(appContext, url, result.durationMs)
        } else if (appContext != null) {
            val config = getConfig()
            ServerHealthMonitor.recordFailure(appContext, url, result.errorMessage, config)
        }

        return result
    }

    suspend fun getLogById(id: Long): ForwardLog? = withContext(Dispatchers.IO) {
        database.forwardLogDao().getLogById(id)
    }

    /**
     * Transmits a pending or retrying outbox log to the server.
     * Decrypts the raw SMS content from the securely stored outbox payload,
     * performs the HTTP forward request, updates the entity status to SUCCESS or FAILED,
     * and redacts sensitive data (OTP and phone numbers) in the persistent log.
     */
    suspend fun transmitPendingLog(logId: Long, fastTimeoutMs: Long? = null): TransmissionResult {
        suspend fun transmit() = deliveryLocks.withLock(logId) {
            try {
                transmitClaimedLog(logId, fastTimeoutMs)
            } catch (expired: OtpExpiredDuringHandoff) {
                currentCoroutineContext().ensureActive()
                updateClaimedLogStatus(logId, ForwardStatus.SKIPPED, expired.message)
                TransmissionResult(false, null, null, expired.message, "", false, 0)
            }
        }
        return if (fastTimeoutMs == null) transmit()
        else withTimeoutOrNull(fastTimeoutMs.coerceIn(250, 60_000)) {
            transmit()
        } ?: TransmissionResult(false, null, null, "ارسال فوری تمام نشد؛ صف پایدار دوباره تلاش می‌کند.", "", false, fastTimeoutMs, isRetryable = true)
    }

    private class OtpExpiredDuringHandoff : CancellationException("اعتبار کد پیامک به پایان رسیده است.")

    private suspend fun dispatchGsmRelay(
        logId: Long,
        log: ForwardLog,
        config: ForwardConfig,
        code: String,
        isFallback: Boolean = false
    ): TransmissionResult {
        val context = appContext
        if (context == null) {
            updateClaimedLogStatus(logId, ForwardStatus.SKIPPED, "این پیامک برای رله GSM راننده معتبر نیست.")
            return TransmissionResult(false, null, null, "Context در دسترس نیست", "", false, 0)
        }
        val waiting = log.status == ForwardStatus.SMS_DISPATCHED &&
            System.currentTimeMillis() - (log.lastRetryTimestamp ?: 0) in 0 until com.example.utils.SmsDispatch.RESULT_TIMEOUT_MS
        if (waiting) return TransmissionResult(false, null, null,
            "در انتظار نتیجه ارسال شبکه سیم‌کارت", "", false, 0, isRetryable = true)
        if (log.retryCount >= com.example.utils.SmsDispatch.MAX_ATTEMPTS) {
            database.forwardLogDao().updateLog(log.copy(errorMessage =
                "تلاش‌های محدود پایان یافت؛ نتیجه آخرین ارسال هنوز تأیید نشده است."))
            return TransmissionResult(false, null, null, "تلاش‌های GSM پایان یافت", "", false, 0)
        }
        if (log.status == ForwardStatus.SMS_DISPATCHED && log.lastRetryTimestamp != null) {
            com.example.utils.SmsDispatch.cancelAttempt(context, logId, log.lastRetryTimestamp)
        }
        val hubs = com.example.enrollment.EnrollmentContract.hubNumbers(config,
            com.example.BuildConfig.DEFAULT_HUB_PHONE_MCI, com.example.BuildConfig.DEFAULT_HUB_PHONE_IRANCELL)
        val route = com.example.utils.CarrierDetector.resolveRoute(log.recipientPhone, hubs.mci, hubs.irancell, context)
        val destinations = listOf(route.primaryNumber, route.failoverNumber).filter { it.isNotBlank() }.distinct()
        com.example.utils.DriverSmsSubscription.seedIfUnknown(context, log.recipientPhone, log.simSlot)
        var attemptLog = log
        var handedToModem = false
        repeat(minOf(destinations.size, com.example.utils.SmsDispatch.MAX_ATTEMPTS - log.retryCount)) {
            if (!handedToModem) {
                requireTransmissionAuthority(config, log.receivedTimestamp)
                val previousAttempt = attemptLog
                val attemptAt = maxOf(System.currentTimeMillis(), (attemptLog.lastRetryTimestamp ?: 0) + 1)
                val destination = destinations[attemptLog.retryCount % destinations.size]
                val summaryText = if (isFallback) "ارسال وب‌هوک ناموفق بود؛ در انتظار نتیجه ارسال پیامک اضطراری به هاب"
                    else "در انتظار نتیجه ارسال پیامک"
                attemptLog = attemptLog.copy(status = ForwardStatus.SMS_DISPATCHED,
                    retryCount = attemptLog.retryCount + 1, lastRetryTimestamp = attemptAt,
                    responseSummary = summaryText, errorMessage = null)
                database.forwardLogDao().updateLog(attemptLog)
                try {
                    val operation = currentCoroutineContext()
                    withTransmissionAuthority(config, log.receivedTimestamp) {
                        handedToModem = SmsRelayHelper.sendFallbackSms(
                            context = context, destinationPhone = destination, driverId = config.driverId,
                            driverPhone = log.recipientPhone, code = code, receivedTimestamp = log.receivedTimestamp,
                            webhookSecret = BarProContract.token(config),
                            simSlot = Regex("SIM (\\d+)").find(log.simSlot)?.groupValues?.get(1)?.toIntOrNull()?.minus(1) ?: -1,
                            subscriptionId = DriverSmsSubscription.id(log.simSlot),
                            sentIntent = SmsDispatch.resultIntent(context, logId, attemptAt, false),
                            deliveryIntent = SmsDispatch.resultIntent(context, logId, attemptAt, true),
                            beforeHandoff = {
                                operation.ensureActive()
                                requireDriverForwardingIntent()
                                requireFreshTimestamp(log.receivedTimestamp)
                            }
                        )
                    }
                } catch (cancelled: CancellationException) {
                    if (!handedToModem) withContext(NonCancellable) {
                        SmsDispatch.cancelAttempt(context, logId, attemptAt)
                        database.forwardLogDao().updateLog(previousAttempt)
                    }
                    throw cancelled
                }
                if (!handedToModem) {
                    com.example.utils.SmsDispatch.cancelAttempt(context, logId, attemptAt)
                    attemptLog = attemptLog.copy(status = ForwardStatus.FAILED,
                        errorMessage = "ارسال GSM انجام نشد؛ پوشش و شارژ سیم‌کارت را بررسی کنید.")
                    database.forwardLogDao().updateLog(attemptLog)
                }
            }
        }
        com.example.service.SmsSyncWorker.enqueue(context, logId,
            if (handedToModem) com.example.utils.SmsDispatch.RESULT_TIMEOUT_MS else 0)
        return TransmissionResult(handedToModem, null, null,
            if (handedToModem) null else "ارسال GSM انجام نشد", "", false, 0,
            isRetryable = attemptLog.retryCount < com.example.utils.SmsDispatch.MAX_ATTEMPTS)
    }

    /** Suspension never lends a stopped or replaced private profile to an old transport attempt. */
    private suspend fun requireTransmissionAuthority(expected: ForwardConfig, timestamp: Long) =
        withTransmissionAuthority(expected, timestamp) { }

    private fun requireDriverForwardingIntent() {
        if (com.example.BuildConfig.APP_ROLE == "DRIVER" && appContext != null &&
            DriverActivationRuntime.isActivationStopped(appContext)) {
            throw CancellationException("Driver forwarding was explicitly stopped")
        }
    }

    private fun requireFreshTimestamp(timestamp: Long) {
        if (!BarProContract.isTimestampAcceptable(timestamp, ServerClock.calibratedNow(appContext))) {
            throw OtpExpiredDuringHandoff()
        }
    }

    private suspend fun withTransmissionAuthority(expected: ForwardConfig, timestamp: Long, action: () -> Unit) {
        val operation = currentCoroutineContext()
        operation.ensureActive()
        withCurrentConfig { current ->
            val unchanged = current.isMasterEnabled && current.userConsentGiven &&
                current.deviceIdentifier == expected.deviceIdentifier && current.driverId == expected.driverId &&
                current.driverPhone == expected.driverPhone && BarProContract.token(current) == BarProContract.token(expected) &&
                com.example.network.ManagedTransport.endpoint(current.endpointUrl) ==
                    com.example.network.ManagedTransport.endpoint(expected.endpointUrl) &&
                current.fallbackServerPhoneNumber == expected.fallbackServerPhoneNumber &&
                current.hubIrancellPhoneNumber == expected.hubIrancellPhoneNumber &&
                current.primarySmsRelayEnabled == expected.primarySmsRelayEnabled &&
                current.enableSmsFallback == expected.enableSmsFallback &&
                (appContext == null || (com.example.utils.PermissionHelper.areForwardingPermissionsGranted(appContext) &&
                    !com.example.update.UpdateStore.getInstance(appContext).blockedByMandatoryUpdate))
            if (!unchanged) throw CancellationException("Forwarding authority changed before transport handoff")
            requireDriverForwardingIntent()
            requireFreshTimestamp(timestamp)
            operation.ensureActive()
            action()
        }
    }

    private fun guardedHttpClient(config: ForwardConfig, timestamp: Long): okhttp3.OkHttpClient =
        client.httpClient.newBuilder().apply {
            interceptors().add(0, okhttp3.Interceptor { chain ->
                try {
                    runBlocking { requireTransmissionAuthority(config, timestamp) }
                } catch (cancelled: CancellationException) {
                    throw com.example.network.ForwardingAuthorityRevokedException(cancelled)
                }
                chain.proceed(chain.request())
            })
        }.build()

    private fun routineTrafficAllowed(context: Context, config: ForwardConfig): Boolean =
        config.isMasterEnabled && config.userConsentGiven &&
            !com.example.update.UpdateStore.getInstance(context).blockedByMandatoryUpdate &&
            com.example.utils.PermissionHelper.areForwardingPermissionsGranted(context)

    private suspend fun transmitClaimedLog(logId: Long, fastTimeoutMs: Long?): TransmissionResult {
        return withContext(Dispatchers.IO) {
        val log = database.forwardLogDao().getLogById(logId)
            ?: return@withContext TransmissionResult(
                isSuccess = false,
                httpStatusCode = null,
                responseBody = null,
                errorMessage = "Log with ID $logId not found",
                payloadSent = "",
                isEncrypted = false,
                durationMs = 0L
            )

        val activeLog = log
        if (activeLog.status == ForwardStatus.SUCCESS) {
            return@withContext TransmissionResult(true, activeLog.httpStatusCode, null, null, "", false, 0)
        }
        val isHubApp = com.example.BuildConfig.APP_ROLE == "HUB"
        if (!isHubApp && activeLog.sender == "HEARTBEAT") {
            val reason = "ارسال دوره‌ای پیامک سلامت متوقف شده است."
            if (activeLog.status != ForwardStatus.SKIPPED) {
                updateClaimedLogStatus(logId, ForwardStatus.SKIPPED, reason)
            }
            return@withContext TransmissionResult(false, null, null, reason, "", false, 0)
        }
        val config = getConfig()
        val calibratedNow = com.example.network.ServerClock.calibratedNow(appContext)
        val updateStore = appContext?.let { com.example.update.UpdateStore.getInstance(it) }
        val earlyStopReason = when {
            updateStore?.blockedByMandatoryUpdate == true -> "ارسال پیامک به دلیل نیاز به به‌روزرسانی ضروری متوقف شده است."
            !config.isMasterEnabled || !config.userConsentGiven -> "ارسال پیامک غیرفعال است."
            appContext != null && !com.example.utils.PermissionHelper.areForwardingPermissionsGranted(appContext) -> "مجوزهای لازم پیامک داده نشده است."
            activeLog.status == ForwardStatus.SKIPPED -> "این پیامک برای ارسال مجاز نیست."
            !isHubApp && activeLog.recipientPhone.isBlank() -> "گیرنده این پیامک قدیمی ثبت نشده؛ ارسال امن ممکن نیست."
            else -> null
        }
        if (earlyStopReason != null) {
            updateClaimedLogStatus(logId, ForwardStatus.SKIPPED, earlyStopReason)
            return@withContext TransmissionResult(false, null, null, earlyStopReason, "", false, 0)
        }

        val rawMessage = try {
            decryptOutbox(log, config)
        } catch (_: Exception) {
            updateClaimedLogStatus(logId, ForwardStatus.SKIPPED, "بازکردن پیامک رمزنگاری‌شده ممکن نیست.")
            return@withContext TransmissionResult(false, null, null, "خطای رمزگشایی پیامک", "", false, 0)
        }

        val relayEnvelope = com.example.utils.SmsFallbackEnvelope.parse(rawMessage)
        val isRelay = relayEnvelope != null
        val sourceTimestamp = relayEnvelope?.timestampMs ?: log.receivedTimestamp

        val recipientStopReason = when {
            !BarProContract.isTimestampAcceptable(sourceTimestamp, calibratedNow) -> "اعتبار کد پیامک به پایان رسیده است."
            !isRelay && !isHubApp && log.recipientPhone != com.example.utils.SmsParser.normalizePhoneNumber(config.driverPhone) -> "شماره راننده از زمان دریافت پیامک تغییر کرده است."
            else -> BarProContract.configurationError(config, requireRecipient = !isRelay && !isHubApp)
        }
        if (recipientStopReason != null) {
            updateClaimedLogStatus(logId, ForwardStatus.SKIPPED, recipientStopReason)
            return@withContext TransmissionResult(false, null, null, recipientStopReason, "", false, 0)
        }

        val activeRules = database.filterRuleDao().getActiveRules()
        val matchedRule = activeRules.firstOrNull { it.label == log.matchedRuleLabel || it.matches(log.sender, rawMessage) }
        requireTransmissionAuthority(config, sourceTimestamp)

        val awaitingGsmReceipt = !isHubApp && log.status in setOf(ForwardStatus.SMS_SENT, ForwardStatus.SMS_DELIVERED)

        // Recover attempts that have not been acknowledged by the modem.
        val isGsmPacket = com.example.BuildConfig.APP_ROLE == "DRIVER" &&
            log.status == ForwardStatus.SMS_DISPATCHED

        if (isGsmPacket) {
            val code = com.example.utils.SmsParser.extractOtp(rawMessage, log.sender) ?: rawMessage
            return@withContext dispatchGsmRelay(logId, log, config, code, isFallback = false)
        }

        // Hub is a pure relay: the coordinated-sender and OTP gates apply to DRIVER only.
        if (!isRelay && !isHubApp && (!com.example.utils.SmsParser.isWhitelistedSender(activeLog.sender) ||
                com.example.utils.SmsParser.extractOtp(rawMessage, activeLog.sender) == null)) {
            val reason = "پیامک از شماره هماهنگ‌شده یا دارای کد معتبر نیست."
            updateClaimedLogStatus(logId, ForwardStatus.SKIPPED, reason)
            return@withContext TransmissionResult(false, null, null, reason, "", false, 0)
        }
        if (!isRelay && isHubApp && com.example.otp.OtpExtractor.extractUtcMsOtpNoSenderGate(rawMessage) == null) {
            val reason = "این پیامک کد OTP معتبر برای بارپرو ندارد."
            updateClaimedLogStatus(logId, ForwardStatus.SKIPPED, reason)
            return@withContext TransmissionResult(false, null, null, reason, "", false, 0)
        }

        // 2. HTTP Forwarding (with X-Webhook-Token header support):
        val token = BarProContract.token(config)
        val driverHttpClient = client.httpClient.newBuilder().apply {
            interceptors().add(0, okhttp3.Interceptor { chain ->
                // Every HTTP retry passes this boundary, including one after backoff or network acquisition.
                try {
                    runBlocking { requireTransmissionAuthority(config, sourceTimestamp) }
                } catch (cancelled: CancellationException) {
                    throw com.example.network.ForwardingAuthorityRevokedException(cancelled)
                }
                val orig = chain.request()
                val req = orig.newBuilder().header("X-Webhook-Token", token).build()
                chain.proceed(req)
            })
        }.build()

        // Cellular Egress Guard (Fail-closed against foreign VPN leak):
        // If device has an active VPN, route the forward request through the physical
        // Iranian cellular network using CellularEgress.
        val mayUseGsm = !isRelay && !awaitingGsmReceipt && !isHubApp &&
            (config.primarySmsRelayEnabled || config.enableSmsFallback)
        val fastHttpBudget = fastTimeoutMs?.takeIf { mayUseGsm && it >= 750L }?.let { it - minOf(it / 3, 800L) }
        val httpTimeout = fastHttpBudget ?: fastTimeoutMs
        val httpConfig = if (awaitingGsmReceipt) {
            config.copy(timeoutSeconds = config.timeoutSeconds.coerceAtMost(8), maxRetries = 0)
        } else if (mayUseGsm && fastTimeoutMs == null) {
            config.copy(timeoutSeconds = config.timeoutSeconds.coerceAtMost(8), maxRetries = config.maxRetries.coerceAtMost(1))
        } else {
            config
        }
        val vpnActive = appContext != null && com.example.network.CellularEgress.isVpnActive(appContext)
        suspend fun postOn(transport: okhttp3.OkHttpClient, timeout: Long?): TransmissionResult {
            if (awaitingGsmReceipt) {
                val code = requireNotNull(SmsParser.extractOtp(rawMessage, activeLog.sender))
                val receipt = client.checkOtpReceipt(httpConfig, code, sourceTimestamp, transport)
                if (receipt.isSuccess || receipt.httpStatusCode in setOf(401, 403, 429)) return receipt
                // If the Hub has not uploaded the packet, direct HTTP can recover it under the same identity.
            }
            return if (isRelay) {
                client.relayGatewaySms(activeLog.sender, rawMessage, httpConfig, timeout, transport)
            } else {
                client.forwardMessage(
                    sender = activeLog.sender, messageBody = rawMessage, timestamp = sourceTimestamp,
                    config = httpConfig, matchedRule = matchedRule, simSlot = activeLog.simSlot,
                    fastTimeoutMs = timeout, clientOverride = transport
                )
            }
        }
        suspend fun sendHttpAttempt(): TransmissionResult = try {
            if (vpnActive) {
                val acquisitionStarted = System.nanoTime()
                val acquireTimeout = httpTimeout?.let { minOf(1_500L, it / 2) } ?: 4_000L
                val egressSession = com.example.network.CellularEgress.acquire(appContext!!, timeoutMs = acquireTimeout)
                if (egressSession != null) {
                    egressSession.use { session ->
                        val elapsed = (System.nanoTime() - acquisitionStarted) / 1_000_000L
                        postOn(session.bind(driverHttpClient), httpTimeout?.minus(elapsed))
                    }
                } else {
                    TransmissionResult(
                        isSuccess = false,
                        httpStatusCode = null,
                        responseBody = null,
                        errorMessage = "فیلترشکن روی گوشی فعال است و امکان اتصال مستقیم به شبکه سلولار ایران میسر نشد.",
                        payloadSent = "",
                        isEncrypted = false,
                        durationMs = 0L,
                        isRetryable = true
                    )
                }
            } else {
                postOn(driverHttpClient, httpTimeout)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            TransmissionResult(
                isSuccess = false,
                httpStatusCode = null,
                responseBody = null,
                errorMessage = t.message ?: "Network error",
                payloadSent = "",
                isEncrypted = false,
                durationMs = 0L,
                isRetryable = true
            )
        }

        // The HTTP call owns its deadline, including its body. A competing coroutine
        // timeout here would discard a 401 or 429 whose headers have already arrived.
        val result = sendHttpAttempt()

        if (awaitingGsmReceipt) {
            if (result.isSuccess) {
                requireTransmissionAuthority(config, sourceTimestamp)
                database.forwardLogDao().updateLog(log.copy(
                    status = ForwardStatus.SUCCESS,
                    forwardedTimestamp = System.currentTimeMillis(),
                    httpStatusCode = result.httpStatusCode,
                    responseSummary = "بارپرو ثبت همین کد را تأیید کرد.",
                    errorMessage = null
                ))
            }
            return@withContext result
        }

        // 3. Cellular SMS Relay Fallback for Drivers if HTTP fails
        if (!result.isSuccess && result.isRetryable && result.httpStatusCode != 429 && mayUseGsm) {
            if (appContext != null) {
                ServerHealthMonitor.recordFailure(appContext, config.endpointUrl, result.errorMessage, config)
            }
            val otpCode = com.example.utils.SmsParser.extractOtp(rawMessage, activeLog.sender)
            if (otpCode != null && appContext != null &&
                com.example.utils.PermissionHelper.isSendSmsGranted(appContext)) {
                return@withContext dispatchGsmRelay(logId, activeLog, config, otpCode, isFallback = true)
            }
        }

        if (result.isSuccess) {
            ServerHealthMonitor.recordSuccess(appContext, config.endpointUrl, result.durationMs, driverHealthProfileId(config))
        } else if (appContext != null) {
            ServerHealthMonitor.recordFailure(appContext, config.endpointUrl, result.errorMessage, config)
        }

        val updatedLog = activeLog.copy(
            forwardedTimestamp = System.currentTimeMillis(),
            status = if (result.isSuccess) ForwardStatus.SUCCESS else if (result.isRetryable) ForwardStatus.FAILED else ForwardStatus.SKIPPED,
            httpStatusCode = result.httpStatusCode,
            responseSummary = LogSanitizer.sanitize(result.responseBody),
            errorMessage = LogSanitizer.sanitize(result.errorMessage),
            isEncrypted = result.isEncrypted,
            payloadPreview = LogSanitizer.sanitize(result.payloadSent),
            endpointUrl = config.endpointUrl,
            durationMs = result.durationMs,
            driverId = config.driverId,
            smsType = result.smsType,
            trackingCode = result.trackingCode ?: activeLog.trackingCode,
            otpCode = LogSanitizer.maskOtp(result.otpCode ?: activeLog.otpCode),
            signature = result.signature ?: activeLog.signature,
            retryCount = activeLog.retryCount + 1,
            lastRetryTimestamp = System.currentTimeMillis()
        )
        database.forwardLogDao().updateLog(updatedLog)

        result
        }
    }

    suspend fun handleSmsDispatchResult(
        logId: Long, attemptAt: Long, resultCode: Int, delivered: Boolean,
        deliveryReport: SmsDispatch.DeliveryReport? = null
    ): Boolean {
        if (delivered && deliveryReport == null) return false
        var retry = false
        var retryImmediately = false
        var revokeAttempt = false
        var checkReceipt = false
        val handled = deliveryLocks.withLock(logId) {
            withContext(Dispatchers.IO) {
                val log = database.forwardLogDao().getLogById(logId) ?: return@withContext false
                if (log.lastRetryTimestamp != attemptAt ||
                    log.status !in setOf(ForwardStatus.SMS_DISPATCHED, ForwardStatus.SMS_SENT) ||
                    (!delivered && log.status == ForwardStatus.SMS_SENT)) return@withContext false
                val expired = !BarProContract.isTimestampAcceptable(
                    log.receivedTimestamp, com.example.network.ServerClock.calibratedNow(appContext)
                )
                val failed = if (delivered) deliveryReport == SmsDispatch.DeliveryReport.FAILED
                    else resultCode != android.app.Activity.RESULT_OK
                val status = when {
                    expired -> ForwardStatus.SKIPPED
                    failed -> ForwardStatus.FAILED
                    delivered && deliveryReport == SmsDispatch.DeliveryReport.DELIVERED -> ForwardStatus.SMS_DELIVERED
                    else -> ForwardStatus.SMS_SENT
                }
                val summary = when {
                    expired || failed -> null
                    status == ForwardStatus.SMS_DELIVERED -> "شبکه تحویل پیامک به هاب را تأیید کرد؛ در انتظار رسید سرور."
                    deliveryReport == SmsDispatch.DeliveryReport.PENDING -> "مرکز پیامک در حال تلاش برای تحویل به هاب است؛ رسید نهایی هنوز نرسیده است."
                    deliveryReport == SmsDispatch.DeliveryReport.UNCONFIRMED -> "وضعیت شبکه دریافت توسط هاب را تأیید نمی‌کند؛ ثبت سرور را در پنل بررسی کنید."
                    else -> "شبکه ارسال پیامک را تأیید کرد؛ در انتظار رسید تحویل هاب."
                }
                val error = when {
                    expired -> "مهلت کد پایان یافته است."
                    failed && delivered -> "شبکه تحویل پیامک به هاب را ناموفق اعلام کرد."
                    failed -> SmsDispatch.errorMessage(resultCode)
                    else -> null
                }
                val recorded = database.forwardLogDao().recordSmsResult(logId, attemptAt, status,
                    System.currentTimeMillis(), summary, error) == 1
                revokeAttempt = recorded && (expired || failed || status == ForwardStatus.SMS_DELIVERED)
                checkReceipt = recorded && !expired && !failed
                retry = recorded && failed && !expired && log.retryCount < com.example.utils.SmsDispatch.MAX_ATTEMPTS
                retryImmediately = retry && !com.example.utils.SmsDispatch.isNetworkUnavailable(resultCode) &&
                    (delivered || log.retryCount == 1)
                recorded
            }
        }
        if (revokeAttempt) {
            appContext?.let { com.example.utils.SmsDispatch.cancelAttempt(it, logId, attemptAt) }
        }
        if (retry) {
            // Origin-wide loss of radio/service must wait for recovery, not burn every attempt.
            if (retryImmediately) transmitPendingLog(logId)
            appContext?.let { com.example.service.SmsSyncWorker.enqueue(it, logId, initialDelayMs = 10_000) }
        }
        if (checkReceipt) appContext?.let { com.example.service.SmsSyncWorker.enqueue(it, logId, initialDelayMs = 5_000) }
        return handled
    }

    /** Generic recovery errors may only affect work that has not entered the modem. */
    suspend fun updateLogStatus(logId: Long, status: ForwardStatus, errorMessage: String? = null) = deliveryLocks.withLock(logId) {
        withContext(Dispatchers.IO) {
            val log = database.forwardLogDao().getLogById(logId) ?: return@withContext
            if (log.status in setOf(ForwardStatus.PENDING, ForwardStatus.FAILED)) {
                updateClaimedLogStatus(logId, status, errorMessage)
            }
        }
    }

    /** Caller owns this log's delivery lock; expiry cannot race an SMS callback. */
    private suspend fun updateClaimedLogStatus(logId: Long, status: ForwardStatus, errorMessage: String? = null) = withContext(Dispatchers.IO) {
        val log = database.forwardLogDao().getLogById(logId) ?: return@withContext
        val updated = log.copy(
            status = status,
            errorMessage = errorMessage ?: log.errorMessage
        )
        database.forwardLogDao().updateLog(updated)
        if (status == ForwardStatus.SKIPPED) log.lastRetryTimestamp?.let { attempt ->
            appContext?.let { SmsDispatch.cancelAttempt(it, logId, attempt) }
        }
    }

    suspend fun retryForwardLog(log: ForwardLog): ForwardLog = withContext(Dispatchers.IO) {
        transmitPendingLog(log.id)
        database.forwardLogDao().getLogById(log.id) ?: log
    }

    /**
     * Transactional outbox for authoritative carrier events:
     * 1. Deduplicates the recipient, fingerprint and source timestamp in Room.
     * 2. Inspects filtering criteria. If excluded or disabled, saves SKIPPED log.
     * 3. If valid for forwarding, inserts into Room with status PENDING inside database.withTransaction.
     * 4. Sanitizes visible log body and masks OTP.
     * 5. Enqueues SmsSyncWorker via WorkManager passing only the logId.
     */
    private data class CapturedSms(val log: ForwardLog, val created: Boolean)

    suspend fun processIncomingSms(
        sender: String, messageBody: String,
        receivedTimestamp: Long = System.currentTimeMillis(), simSlot: String = "SIM 1"
    ): ForwardLog = withContext(Dispatchers.IO) {
        val captured = captureIncomingSms(sender, messageBody, receivedTimestamp, simSlot)
        if (!captured.created) return@withContext captured.log
        if (com.example.BuildConfig.APP_ROLE == "DRIVER") appContext?.let {
            com.example.utils.DriverSmsSubscription.remember(it, captured.log.recipientPhone, simSlot)
        }
        // Durable recovery precedes the fast attempt, but starts after it normally completes.
        appContext?.let { com.example.service.SmsSyncWorker.enqueue(it, captured.log.id, initialDelayMs = 5_000) }
        try {
            transmitPendingLog(captured.log.id, fastTimeoutMs = 2_500L)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            updateLogStatus(captured.log.id, ForwardStatus.FAILED, "ارسال در صف پایدار باقی ماند؛ دوباره تلاش می‌شود.")
        }
        database.forwardLogDao().getLogById(captured.log.id) ?: captured.log
    }

    private suspend fun captureIncomingSms(
        sender: String,
        messageBody: String,
        receivedTimestamp: Long = System.currentTimeMillis(),
        simSlot: String = "SIM 1"
    ): CapturedSms = ingestionMutex.withLock {
        withContext(Dispatchers.IO) {
        // Notification listeners and other captures are not carrier proof. Never enqueue activation as OTP.
        if (messageBody.startsWith(com.example.enrollment.BootstrapSms.PREFIX)) {
            return@withContext CapturedSms(ForwardLog(sender = sender, messageBody = "[SIM activation]",
                receivedTimestamp = receivedTimestamp, status = ForwardStatus.SKIPPED,
                errorMessage = "تأیید سیم‌کارت از مسیر مستقل دریافت پیامک انجام می‌شود."), false)
        }
        // Notification time and title cannot establish a carrier timestamp or origin.
        if (simSlot == "Notification Listener") {
            return@withContext CapturedSms(ForwardLog(sender = sender, messageBody = LogSanitizer.sanitize(messageBody),
                receivedTimestamp = receivedTimestamp, status = ForwardStatus.SKIPPED,
                errorMessage = "در انتظار دریافت مستقیم پیامک و شناسه سیم‌کارت"), false)
        }
        val fingerprint = com.example.utils.SmsParser.computeFingerprint(sender, messageBody)

        val config = try {
            getConfig()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.e(TAG, "Secure storage unavailable while capturing SMS: ${error.javaClass.simpleName}")
            val log = ForwardLog(
                sender = sender,
                messageBody = LogSanitizer.sanitize(messageBody),
                receivedTimestamp = receivedTimestamp,
                status = ForwardStatus.SKIPPED,
                errorMessage = "ذخیره‌سازی امن از کار افتاد؛ برنامه را باز کرده و اتصال امن را دوباره فعال کنید.",
                smsType = com.example.utils.SmsParser.detectSmsType(messageBody, sender),
                simSlot = simSlot,
                otpCode = LogSanitizer.maskOtp(com.example.utils.SmsParser.extractOtp(messageBody, sender)),
                messageFingerprint = fingerprint
            )
            val id = database.forwardLogDao().insertLog(log)
            val resultLog = log.copy(id = id)
            return@withContext CapturedSms(resultLog, false)
        }
        val relayEnvelope = com.example.utils.SmsFallbackEnvelope.parse(messageBody)
        val isRelay = relayEnvelope != null
        val sourceTimestamp = relayEnvelope?.timestampMs ?: receivedTimestamp

        if (messageBody.trimStart().startsWith("BP1#") && relayEnvelope == null) {
            return@withContext CapturedSms(ForwardLog(sender = sender, messageBody = "[Invalid BP1 relay]",
                receivedTimestamp = receivedTimestamp, status = ForwardStatus.SKIPPED,
                errorMessage = "قالب یا اندازه پاکت BP1 معتبر نیست."), false)
        }
        if (relayEnvelope != null && (com.example.BuildConfig.APP_ROLE != "HUB" ||
                SmsParser.normalizeCarrierPhone(sender) != relayEnvelope.phone)) {
            return@withContext CapturedSms(ForwardLog(sender = sender, messageBody = "[Invalid BP1 origin]",
                receivedTimestamp = sourceTimestamp, status = ForwardStatus.SKIPPED,
                errorMessage = "شماره فرستندهٔ پیامک با پاکت راننده مطابقت ندارد."), false)
        }
        // Legacy Hubs can pre-filter with the shared secret. Device-scoped Hubs possess only their
        // own HTTP credential, so the authenticated gateway verifies the Driver HMAC authoritatively.
        val scopedHub = com.example.BuildConfig.APP_ROLE == "HUB" &&
            com.example.enrollment.HubInstallContract.TOKEN.matches(BarProContract.token(config))
        if (relayEnvelope != null && !scopedHub) {
            val relaySecret = BarProContract.token(config)
            if (!com.example.utils.SmsFallbackEnvelope.verifyForHub(relayEnvelope, relaySecret)
            ) {
                val log = ForwardLog(
                    sender = sender,
                    messageBody = LogSanitizer.sanitize(messageBody),
                    receivedTimestamp = receivedTimestamp,
                    status = ForwardStatus.SKIPPED,
                    errorMessage = "امضای پاکت BP1 معتبر نیست؛ پیامک رله نادیده گرفته شد.",
                    endpointUrl = config.endpointUrl,
                    driverId = config.driverId,
                    smsType = com.example.data.model.SmsType.OTHER,
                    simSlot = simSlot,
                    otpCode = null
                )
                val id = database.forwardLogDao().insertLog(log)
                val resultLog = log.copy(id = id)
                android.util.Log.w(TAG, "Rejected BP1 envelope with invalid HMAC from $sender")
                return@withContext CapturedSms(resultLog, false)
            }
        }

        val recipient = if (isRelay) relayEnvelope!!.phone else com.example.utils.SmsParser.normalizePhoneNumber(config.driverPhone)
        val dao = database.forwardLogDao()
        val previous = if (isRelay) dao.findRelayCapture(fingerprint, recipient)
            else dao.findCapture(fingerprint, recipient, sourceTimestamp)
        if (previous != null) return@withContext CapturedSms(previous, false)

        // 0. Strictly accept messages only from coordinated senders (or valid signed relay envelopes)
        // Hub role is a pure relay – any sender is allowed; whitelist gate applies only to DRIVER.
        val isDriverRole = com.example.BuildConfig.APP_ROLE == "DRIVER"
        if (isDriverRole && !isRelay && !com.example.utils.SmsParser.isWhitelistedSender(sender)) {
            val log = ForwardLog(
                sender = sender,
                messageBody = LogSanitizer.sanitize(messageBody),
                receivedTimestamp = receivedTimestamp,
                status = ForwardStatus.SKIPPED,
                errorMessage = "پیامک فیلتر شد: شماره فرستنده در لیست شماره‌های هماهنگ‌شده نیست",
                endpointUrl = config.endpointUrl,
                driverId = config.driverId,
                smsType = com.example.data.model.SmsType.OTHER,
                simSlot = simSlot,
                otpCode = null
            )
            val id = database.forwardLogDao().insertLog(log)
            val resultLog = log.copy(id = id)
            return@withContext CapturedSms(resultLog, false)
        }

        // 0b. If filterUtcmsOnly is enabled, reject bank/ad content even from whitelisted senders
        // Hub is a pure relay; this filter applies only to DRIVER role.
        if (config.filterUtcmsOnly && isDriverRole && !isRelay && !com.example.utils.SmsParser.isUtcmsSms(sender, messageBody)) {
            val log = ForwardLog(
                sender = sender,
                messageBody = LogSanitizer.sanitize(messageBody),
                receivedTimestamp = receivedTimestamp,
                status = ForwardStatus.SKIPPED,
                errorMessage = "پیامک فیلتر شد: فیلتر هوشمند فقط پیامک‌های سامانه بارنامه و بارپرو را مجاز می‌داند",
                endpointUrl = config.endpointUrl,
                driverId = config.driverId,
                smsType = com.example.data.model.SmsType.OTHER,
                simSlot = simSlot,
                otpCode = LogSanitizer.maskOtp(com.example.utils.SmsParser.extractOtp(messageBody, sender))
            )
            val id = database.forwardLogDao().insertLog(log)
            val resultLog = log.copy(id = id)
            return@withContext CapturedSms(resultLog, false)
        }

        // 1. Check if master toggle is enabled and required SMS permissions are granted
        val permissionsMissing = appContext != null && !com.example.utils.PermissionHelper.areForwardingPermissionsGranted(appContext)
        if (!config.isMasterEnabled || !config.userConsentGiven || permissionsMissing) {
            val stopReason = if (!config.isMasterEnabled || !config.userConsentGiven) {
                "سرویس فوروارد در تنظیمات غیرفعال است"
            } else {
                "مجوزهای لازم پیامک داده نشده است"
            }
            val log = ForwardLog(
                sender = sender,
                messageBody = LogSanitizer.sanitize(messageBody),
                receivedTimestamp = receivedTimestamp,
                status = ForwardStatus.SKIPPED,
                errorMessage = stopReason,
                endpointUrl = config.endpointUrl,
                driverId = config.driverId,
                smsType = com.example.utils.SmsParser.detectSmsType(messageBody, sender),
                simSlot = simSlot,
                otpCode = LogSanitizer.maskOtp(com.example.utils.SmsParser.extractOtp(messageBody, sender))
            )
            val id = database.forwardLogDao().insertLog(log)
            val resultLog = log.copy(id = id)
            return@withContext CapturedSms(resultLog, false)
        }

        // 2. Check filter rules if in SPECIFIC_RULES_ONLY mode
        var matchedRule: FilterRule? = null
        if (config.filterMode == ForwardFilterMode.SPECIFIC_RULES_ONLY && !isRelay) {
            val activeRules = database.filterRuleDao().getActiveRules()
            matchedRule = activeRules.firstOrNull { it.matches(sender, messageBody) }

            if (matchedRule == null) {
                val log = ForwardLog(
                    sender = sender,
                    messageBody = LogSanitizer.sanitize(messageBody),
                    receivedTimestamp = receivedTimestamp,
                    status = ForwardStatus.SKIPPED,
                    errorMessage = "شماره فرستنده $sender با هیچ‌یک از قوانین فعال همخوانی ندارد",
                    endpointUrl = config.endpointUrl,
                    driverId = config.driverId,
                    smsType = com.example.utils.SmsParser.detectSmsType(messageBody, sender),
                    simSlot = simSlot,
                    otpCode = LogSanitizer.maskOtp(com.example.utils.SmsParser.extractOtp(messageBody, sender))
                )
                val id = database.forwardLogDao().insertLog(log)
                val resultLog = log.copy(id = id)
                return@withContext CapturedSms(resultLog, false)
            }
        }

        val ruleLabel = if (isRelay) "رله درگاه هاب (Relay Gateway)" else (matchedRule?.label ?: if (config.filterMode == ForwardFilterMode.ALL_MESSAGES) "تمام پیامک‌ها (All Messages)" else "قانون اختصاصی")
        val smsType = if (isRelay) com.example.data.model.SmsType.UTCMS_OTP else com.example.utils.SmsParser.detectSmsType(messageBody, sender)
        val trackingCode = if (isRelay) null else com.example.utils.SmsParser.extractTrackingCode(messageBody)
        // Hub is a pure relay: OTP extraction must not depend on the coordinated-sender whitelist.
        val extractedOtp = when {
            isRelay -> relayEnvelope?.code
            isDriverRole -> com.example.utils.SmsParser.extractOtp(messageBody, sender)
            else -> com.example.otp.OtpExtractor.extractUtcMsOtpNoSenderGate(messageBody)
        }
        if (extractedOtp == null) {
            val skipped = ForwardLog(sender = sender, messageBody = LogSanitizer.sanitize(messageBody),
                receivedTimestamp = receivedTimestamp, status = ForwardStatus.SKIPPED,
                errorMessage = "این پیامک کد OTP معتبر برای بارپرو ندارد.", smsType = smsType)
            return@withContext CapturedSms(skipped.copy(id = database.forwardLogDao().insertLog(skipped)), false)
        }
        val outboxKey = try {
            requireNotNull(secureStorage) { "Secure storage unavailable" }.getOrCreateOutboxKey()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            stopForStorageFailure()
            val skipped = ForwardLog(
                sender = sender,
                messageBody = LogSanitizer.sanitize(messageBody),
                receivedTimestamp = receivedTimestamp,
                status = ForwardStatus.SKIPPED,
                errorMessage = "ذخیره‌سازی امن از کار افتاد؛ برنامه را باز کرده و اتصال امن را دوباره فعال کنید.",
                endpointUrl = config.endpointUrl,
                driverId = config.driverId,
                smsType = smsType,
                simSlot = simSlot,
                otpCode = LogSanitizer.maskOtp(extractedOtp),
                messageFingerprint = fingerprint
            )
            val id = database.forwardLogDao().insertLog(skipped)
            val resultLog = skipped.copy(id = id)
            return@withContext CapturedSms(resultLog, false)
        }
        val enc = AesEncryptionUtils.encrypt(messageBody, outboxKey)
        val encryptedPayload = "v2:" + enc.iv + ":" + enc.ciphertext

        // Transactional Outbox Step 1: Insert into Room with PENDING status inside database.withTransaction
        val insertedLog = database.withTransaction {
            val initialLog = ForwardLog(
                sender = sender,
                messageBody = LogSanitizer.sanitize(messageBody), // Redacted for DB & UI
                receivedTimestamp = sourceTimestamp,
                forwardedTimestamp = null,
                status = ForwardStatus.PENDING,
                matchedRuleLabel = ruleLabel,
                endpointUrl = config.endpointUrl,
                driverId = config.driverId,
                smsType = smsType,
                trackingCode = trackingCode,
                otpCode = LogSanitizer.maskOtp(extractedOtp), // Redacted as ***
                signature = null,
                retryCount = 0,
                simSlot = simSlot,
                encryptedBody = encryptedPayload,
                recipientPhone = recipient,
                messageFingerprint = fingerprint
            )
            val id = database.forwardLogDao().insertLog(initialLog)
            initialLog.copy(id = id)
        }

        CapturedSms(insertedLog, true)
        }
    }

    suspend fun queryAndSendOtpForServer(
        senderQuery: String,
        requestedTimestamp: Long = System.currentTimeMillis(),
        toleranceMinutes: Int = 15
    ): OtpInquiryExecutionResult = withContext(Dispatchers.IO) {
        val config = getConfig()
        val minTime = requestedTimestamp - (toleranceMinutes * 60 * 1000L)

        val candidateLog = database.forwardLogDao().getClosestLogForSender(senderQuery.trim(), requestedTimestamp)
            ?: database.forwardLogDao().getLogsForSenderSince(senderQuery.trim(), minTime).firstOrNull()


        if (candidateLog == null) {
            return@withContext OtpInquiryExecutionResult(
                isSuccess = false,
                otpCode = null,
                matchedLog = null,
                transmissionResult = null,
                message = "هیچ پیامکی از شماره یا سامانه «$senderQuery» در بازه زمانی درخواستی یافت نشد."
            )
        }

        if (!config.isMasterEnabled || !config.userConsentGiven || candidateLog.status == ForwardStatus.SKIPPED ||
            candidateLog.recipientPhone != com.example.utils.SmsParser.normalizePhoneNumber(config.driverPhone) ||
            !BarProContract.isTimestampAcceptable(
                candidateLog.receivedTimestamp, com.example.network.ServerClock.calibratedNow(appContext)
            )) {
            return@withContext OtpInquiryExecutionResult(false, null, candidateLog, null, "پیامک مجاز و تازه برای این گیرنده یافت نشد.")
        }
        requireTransmissionAuthority(config, candidateLog.receivedTimestamp)
        val rawMessage = try {
            decryptOutbox(candidateLog, config)
        } catch (_: Exception) {
            return@withContext OtpInquiryExecutionResult(false, null, candidateLog, null, "رمزگشایی پیامک ممکن نیست.")
        }

        val otpResult = com.example.otp.OtpExtractor.extractOtp(
            sender = candidateLog.sender,
            rawMessage = rawMessage,
            timestamp = candidateLog.receivedTimestamp
        )

        val otpCode = otpResult.code
        if (otpCode.isNullOrBlank()) {
            return@withContext OtpInquiryExecutionResult(
                isSuccess = false,
                otpCode = null,
                matchedLog = candidateLog,
                transmissionResult = null,
                message = "پیامک فرستنده یافت شد اما کد اعتبارسنجی (OTP) در متن آن شناسایی نشد."
            )
        }

        requireTransmissionAuthority(config, candidateLog.receivedTimestamp)
        val guardedClient = guardedHttpClient(config, candidateLog.receivedTimestamp)
        suspend fun sendInquiry(transport: okhttp3.OkHttpClient) = client.sendOtpInquiryResponse(
            sender = candidateLog.sender, otpCode = otpCode,
            requestedTimestamp = requestedTimestamp, smsTimestamp = candidateLog.receivedTimestamp,
            rawMessage = rawMessage,
            matchedRuleLabel = candidateLog.matchedRuleLabel ?: "استعلام سرور (On-Demand)",
            config = config, clientOverride = transport
        )
        val vpnActive = appContext != null && com.example.network.CellularEgress.isVpnActive(appContext)
        val transmission = if (vpnActive) {
            val egressSession = com.example.network.CellularEgress.acquire(appContext!!, timeoutMs = 4000L)
            if (egressSession != null) {
                egressSession.use { session ->
                    requireTransmissionAuthority(config, candidateLog.receivedTimestamp)
                    sendInquiry(session.bind(guardedClient))
                }
            } else {
                requireTransmissionAuthority(config, candidateLog.receivedTimestamp)
                TransmissionResult(false, null, null,
                    "فیلترشکن فعال است و اتصال مستقیم به شبکه سلولار ایران میسر نشد.", "", false, 0,
                    isRetryable = true)
            }
        } else {
            sendInquiry(guardedClient)
        }

        if (transmission.isSuccess) {
            ServerHealthMonitor.recordSuccess(appContext, config.endpointUrl, transmission.durationMs, driverHealthProfileId(config))
        } else if (appContext != null) {
            ServerHealthMonitor.recordFailure(appContext, config.endpointUrl, transmission.errorMessage, config)
        }

        val otpLog = ForwardLog(
            sender = candidateLog.sender,
            messageBody = LogSanitizer.sanitize("[پاسخ استعلام OTP: ***] $rawMessage"),
            receivedTimestamp = candidateLog.receivedTimestamp,
            forwardedTimestamp = System.currentTimeMillis(),
            status = if (transmission.isSuccess) ForwardStatus.SUCCESS else ForwardStatus.FAILED,
            httpStatusCode = transmission.httpStatusCode,
            responseSummary = transmission.responseBody,
            errorMessage = transmission.errorMessage,
            matchedRuleLabel = "پاسخ استعلام OTP سرور",
            isEncrypted = transmission.isEncrypted,
            payloadPreview = LogSanitizer.sanitize(transmission.payloadSent),
            endpointUrl = config.endpointUrl,
            durationMs = transmission.durationMs,
            otpCode = LogSanitizer.maskOtp(otpCode)
        )
        database.forwardLogDao().insertLog(otpLog)

        OtpInquiryExecutionResult(
            isSuccess = transmission.isSuccess,
            otpCode = otpCode,
            matchedLog = candidateLog,
            transmissionResult = transmission,
            message = if (transmission.isSuccess) "کد اعتبارسنجی با موفقیت به سرور تحویل داده شد." else "خطا در ارسال به سرور: ${transmission.errorMessage}"
        )
    }

    suspend fun syncOfflinePendingLogs(): Int = recoverOfflinePendingLogs().confirmed

    internal data class RecoveryResult(val confirmed: Int, val retryable: Boolean)

    private val recoveryLock = Mutex()

    internal suspend fun recoverOfflinePendingLogs(): RecoveryResult = recoveryLock.withLock {
        val config = getConfig()
        if (!config.isMasterEnabled || !config.userConsentGiven || config.endpointUrl.isBlank()) {
            return@withLock RecoveryResult(0, false)
        }
        val logs = database.forwardLogDao()
        val through = logs.lastLogId()
        val parallelism = if (com.example.BuildConfig.APP_ROLE == "HUB") 8 else 1
        var after = 0L
        var confirmed = 0
        var retryable = false
        while (after < through) {
            val page = logs.getRecoveryPage(after, through, limit = 32)
            if (page.isEmpty()) break
            for (batch in page.chunked(parallelism)) {
                requireTransmissionAuthority(config, ServerClock.calibratedNow(appContext))
                val results = coroutineScope { batch.map { id -> async { transmitPendingLog(id) } }.awaitAll() }
                confirmed += results.count { it.isSuccess && it.httpStatusCode != null }
                retryable = retryable || results.any { it.isRetryable }
            }
            after = page.last()
        }
        RecoveryResult(confirmed, retryable)
    }

    suspend fun performHeartbeatAndCommandPoll(): com.example.network.HeartbeatResult = withContext(Dispatchers.IO) {
        val config = getConfig()
        val context = appContext ?: return@withContext com.example.network.HeartbeatResult(
            isSuccess = false,
            httpCode = null,
            pendingCommand = null,
            durationMs = 0L,
            errorMessage = "Context not available"
        )

        if (!routineTrafficAllowed(context, config)) return@withContext com.example.network.HeartbeatResult(
            false, null, null, 0L, "ارسال پیامک غیرفعال است یا مجوزهای لازم داده نشده است."
        )
        if (com.example.BuildConfig.APP_ROLE == "DRIVER") {
            return@withContext coalesceDriverHeartbeat(context, config)
        }
        val timestamp = System.currentTimeMillis()
        val deviceStatus = com.example.network.DeviceStatusHelper.getDeviceStatus(context)
        val pendingFailedCount = database.forwardLogDao().getFailedLogsCountDirect()

        requireTransmissionAuthority(config, timestamp)
        val result = client.sendHeartbeat(config, deviceStatus, pendingFailedCount,
            clientOverride = guardedHttpClient(config, timestamp))
        if (result.isSuccess) {
            ServerHealthMonitor.recordSuccess(context, config.endpointUrl, result.durationMs)

            if (config.enableAutoOfflineSync && pendingFailedCount > 0) {
                com.example.service.SmsSyncWorker.enqueueBatchSync(context)
            }
        } else {
            ServerHealthMonitor.recordFailure(context, config.endpointUrl, result.errorMessage, config)
        }

        result
    }

    /** The service, alarm and maintenance worker can all wake for the same check. */
    private suspend fun coalesceDriverHeartbeat(context: Context, config: ForwardConfig): HeartbeatResult =
        driverHeartbeatLock.withLock {
            if (driverHeartbeatGate.isFresh(config, SystemClock.elapsedRealtime())) {
                return@withLock HeartbeatResult(false, null, null, 0L, "بررسی خودکار همین نوبت انجام شده است.")
            }
            val result = pingDriverHealth(context, config)
            // Only a successful ping may suppress the next heartbeat; a failure
            // must stay retryable immediately instead of looking "just checked".
            driverHeartbeatGate.record(config, result.isSuccess, SystemClock.elapsedRealtime())
            HeartbeatResult(result.isSuccess, result.httpStatusCode, null, result.durationMs, result.errorMessage)
        }

    /**
     * Executes the retention policy manually or programmatically, deleting successful
     * forward logs older than the specified number of days (default 7 days).
     */
    suspend fun cleanOldSuccessfulLogs(daysOlderThan: Int = 7): Int = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(daysOlderThan.toLong())
        database.forwardLogDao().deleteOldSuccessfulLogs(cutoff)
    }

    companion object {
        private const val TAG = "SmsForwardRepository"
        internal const val DEFAULT_SMS_PROBE_POLL_DELAY_MS = 3_000L
        internal const val DEFAULT_SMS_PROBE_MAX_POLLS = 25
        internal const val DEFAULT_SMS_PROBE_TIMEOUT_MS = 75_000L
        // Server sms_health_check presence stays valid for 24h (FORWARDER_SMS_HEARTBEAT_STALE_SECONDS);
        // cap offline GSM liveness to at most one SMS per 24 hours.
        internal const val DRIVER_SMS_LIVENESS_MIN_INTERVAL_MS = 24 * 60 * 60_000L
        private val ingestionMutex = Mutex()
        private val transmissionMutex = Mutex()

        @Volatile
        private var INSTANCE: SmsForwardRepository? = null

        fun getInstance(context: Context): SmsForwardRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE?.let { return@synchronized it }
                val database = AppDatabase.getDatabase(context)
                val appCtx = context.applicationContext
                val instance = SmsForwardRepository(database, client = SmsForwarderClient(appContext = appCtx), appContext = appCtx)
                INSTANCE = instance
                instance
            }
        }
    }
}
