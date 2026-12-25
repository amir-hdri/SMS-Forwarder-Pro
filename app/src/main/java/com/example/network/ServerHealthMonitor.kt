package com.example.network

import android.content.Context
import com.example.BuildConfig
import com.example.data.model.ForwardConfig
import com.example.service.ServerHealthNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest

enum class ServerHealthStatus {
    CONNECTED,      // Server is online, responding with 200 OK
    CHECKING,       // Health check ping in progress
    DISCONNECTED,   // Server is unreachable, network error or timeout
    UNKNOWN         // Not yet tested
}

data class ServerHealthState(
    val status: ServerHealthStatus = ServerHealthStatus.UNKNOWN,
    val lastSuccessTimestamp: Long = 0L,
    val lastCheckedTimestamp: Long = 0L,
    val consecutiveFailures: Int = 0,
    val lastLatencyMs: Long = 0L,
    val lastErrorMessage: String? = null,
    val endpointUrl: String = "",
    val isAlertActive: Boolean = false,
    val driverProfileId: String? = null
) {
    val statusLabelFa: String get() = when (status) {
        ServerHealthStatus.CONNECTED -> "متصل و آنلاین"
        ServerHealthStatus.CHECKING -> "در حال بررسی"
        ServerHealthStatus.DISCONNECTED -> "قطع ارتباط"
        ServerHealthStatus.UNKNOWN -> "بررسی نشده"
    }
}

object ServerHealthMonitor {

    private const val FAILURE_DEBOUNCE_WINDOW_MS = 30_000L

    private val stateLock = Any()
    private val periodicLock = Any()
    private val _healthState = MutableStateFlow(ServerHealthState())
    val healthState: StateFlow<ServerHealthState> = _healthState.asStateFlow()

    @Volatile
    private var lastFailureCountedTimestampMs: Long = 0L

    private var periodicJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO)

    internal fun reset() {
        synchronized(stateLock) {
            lastFailureCountedTimestampMs = 0L
            _healthState.value = ServerHealthState()
        }
    }

    internal fun isPeriodicMonitoringActive(): Boolean = synchronized(periodicLock) { periodicJob?.isActive == true }

    internal fun currentPeriodicJob(): Job? = synchronized(periodicLock) { periodicJob }

    fun recordSuccess(context: Context?, endpointUrl: String, latencyMs: Long = 0L, driverProfileId: String? = null) {
        val wasAlertActive = synchronized(stateLock) {
            val currentState = _healthState.value.takeIf { it.driverProfileId == driverProfileId } ?: ServerHealthState()
            val previouslyAlerting = currentState.isAlertActive
            val now = System.currentTimeMillis()
            lastFailureCountedTimestampMs = 0L

            _healthState.value = currentState.copy(
                status = ServerHealthStatus.CONNECTED,
                lastSuccessTimestamp = now,
                lastCheckedTimestamp = now,
                consecutiveFailures = 0,
                lastLatencyMs = latencyMs,
                lastErrorMessage = null,
                endpointUrl = endpointUrl,
                isAlertActive = false,
                driverProfileId = driverProfileId
            )
            previouslyAlerting
        }

        if (wasAlertActive && context != null) {
            ServerHealthNotifier.showRecoveryNotification(context, endpointUrl)
        }
    }

    fun recordFailure(
        context: Context,
        endpointUrl: String,
        errorMessage: String?,
        config: ForwardConfig,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val alertPayload = synchronized(stateLock) {
            val profileId = driverHealthProfileId(config)
            val currentState = _healthState.value.takeIf { it.driverProfileId == profileId } ?: ServerHealthState()
            val sameProfileIncident = _healthState.value.driverProfileId == profileId &&
                currentState.status == ServerHealthStatus.DISCONNECTED &&
                currentState.consecutiveFailures > 0 &&
                lastFailureCountedTimestampMs > 0L &&
                nowMs >= lastFailureCountedTimestampMs &&
                (nowMs - lastFailureCountedTimestampMs) < FAILURE_DEBOUNCE_WINDOW_MS
            val newFailures = if (sameProfileIncident) currentState.consecutiveFailures else currentState.consecutiveFailures + 1
            if (!sameProfileIncident) {
                lastFailureCountedTimestampMs = nowMs
            }
            val shouldShowAlert = config.enableHealthAlertNotification &&
                    config.isMasterEnabled &&
                    newFailures >= config.healthFailureThreshold

            _healthState.value = currentState.copy(
                status = ServerHealthStatus.DISCONNECTED,
                lastCheckedTimestamp = nowMs,
                consecutiveFailures = newFailures,
                lastErrorMessage = errorMessage,
                endpointUrl = endpointUrl,
                isAlertActive = shouldShowAlert || currentState.isAlertActive,
                driverProfileId = profileId
            )

            if (shouldShowAlert && (!sameProfileIncident || !currentState.isAlertActive)) {
                Pair(newFailures, currentState.lastSuccessTimestamp)
            } else {
                null
            }
        }

        if (alertPayload != null) {
            ServerHealthNotifier.showDisconnectedAlert(
                context = context,
                endpointUrl = endpointUrl,
                consecutiveFailures = alertPayload.first,
                errorMessage = errorMessage,
                lastSuccessTimestamp = alertPayload.second
            )
        }
    }

    suspend fun performHealthPing(
        context: Context,
        config: ForwardConfig,
        client: SmsForwarderClient,
        clientOverride: okhttp3.OkHttpClient? = null,
        publish: suspend (TransmissionResult) -> Unit = { recordHealthResult(context, config, it) }
    ): TransmissionResult = withContext(Dispatchers.IO) {
        if (!config.isMasterEnabled || !config.userConsentGiven || config.endpointUrl.isBlank() ||
            com.example.update.UpdateStore.getInstance(context).blockedByMandatoryUpdate) {
            return@withContext TransmissionResult(false, null, null, "پایش سلامت سرور غیرفعال است.", "", false, 0)
        }

        val permissions = mapOf(
            "receive_sms" to com.example.utils.PermissionHelper.isReceiveSmsGranted(context),
            "send_sms" to com.example.utils.PermissionHelper.isSendSmsGranted(context),
            "battery_optimization_ignored" to com.example.utils.PermissionHelper.isBatteryOptimizationIgnored(context)
        )
        val result = client.checkHealth(config, permissions, clientOverride)
        publish(result)
        result
    }

    internal fun recordHealthResult(context: Context, config: ForwardConfig, result: TransmissionResult) {
        if (result.isSuccess) {
            recordSuccess(context, config.endpointUrl, result.durationMs, driverHealthProfileId(config))
        } else {
            recordFailure(context, config.endpointUrl, result.errorMessage, config)
        }
    }

    fun startPeriodicMonitoring(
        context: Context,
        configProvider: suspend () -> ForwardConfig,
        client: SmsForwarderClient,
        onPeriodicTick: (suspend () -> Unit)? = null,
        restartIfActive: Boolean = true
    ) {
        synchronized(periodicLock) {
            if (!restartIfActive && periodicJob?.isActive == true) return
            periodicJob?.cancel()
            periodicJob = scope.launch {
                while (isActive) {
                    val config = configProvider()
                    if (config.isMasterEnabled && config.userConsentGiven &&
                        !com.example.update.UpdateStore.getInstance(context).blockedByMandatoryUpdate) {
                        try {
                            // The repository callback owns current-profile checks and the single heartbeat.
                            if (onPeriodicTick != null) onPeriodicTick.invoke()
                            else if (com.example.BuildConfig.APP_ROLE != "DRIVER") performHealthPing(context, config, client)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }

                    val intervalMinutes = config.healthCheckIntervalMinutes.coerceIn(1, 60)
                    delay(intervalMinutes * 60 * 1000L)
                }
            }
        }
    }

    fun stopPeriodicMonitoring(context: Context? = null) {
        synchronized(periodicLock) {
            periodicJob?.cancel()
            periodicJob = null
        }
        if (context != null) {
            ServerHealthNotifier.dismissDisconnectedAlert(context)
        }
    }

    fun triggerTestAlert(context: Context, endpointUrl: String) {
        ServerHealthNotifier.showDisconnectedAlert(
            context = context,
            endpointUrl = endpointUrl,
            consecutiveFailures = 3,
            errorMessage = "تست آزمایشی نوتیفیکیشن قطعی اتصال توسط کاربر",
            lastSuccessTimestamp = System.currentTimeMillis() - 1000 * 60 * 12
        )
    }
}

/** Bind observations to the credentialed profile without persisting its credential. */
internal fun driverHealthProfileId(config: ForwardConfig): String? {
    if (BuildConfig.APP_ROLE != "DRIVER" || config.driverPhone.isBlank()) return null
    val parts = listOf(config.driverPhone, config.deviceIdentifier, config.driverId,
        ManagedTransport.endpoint(config.endpointUrl), BarProContract.token(config))
    return MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u0000").toByteArray())
        .joinToString("") { "%02x".format(it) }
}
