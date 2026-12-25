package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.ForwardConfig
import com.example.data.repository.DriverSmsProbeResult
import com.example.data.repository.SmsForwardRepository
import com.example.network.ServerHealthMonitor
import com.example.network.ServerHealthStatus
import com.example.network.SmsForwarderClient
import com.example.service.ServerHealthNotifier
import com.example.service.SmsForwarderService
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSmsManager
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DriverHeartbeatAndProbeReliabilityTest {
    @get:org.junit.Rule val secureStorage = SecureStorageTestRule()

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private val driverPhone = "09120000001"
    private val token = "a".repeat(64)

    private fun driverConfig() = ForwardConfig(
        isMasterEnabled = true,
        userConsentGiven = true,
        setupCompleted = true,
        allowCleartextTransport = true,
        isEncryptionEnabled = false,
        driverPhone = driverPhone,
        authHeaderValue = token,
        endpointUrl = "http://87.107.160.251/api/v1/otp/sms-forwarder/$driverPhone",
        fallbackServerPhoneNumber = "09966567754",
        hubIrancellPhoneNumber = "09047119812",
        enableHealthAlertNotification = true,
        healthFailureThreshold = 2
    )

    private fun modem(): SmsManager = if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(SmsManager::class.java).createForSubscriptionId(17)
    } else {
        @Suppress("DEPRECATION")
        SmsManager.getSmsManagerForSubscriptionId(17)
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        ServerHealthMonitor.reset()
        ServerHealthNotifier.dismissDisconnectedAlert(context)
    }

    @After
    fun tearDown() {
        ServerHealthMonitor.stopPeriodicMonitoring(context)
        ServerHealthMonitor.reset()
        db.close()
    }

    @Test
    fun rapidBackToBackFailuresWithinCooldownWindowCountAsSingleOutageIncident() {
        assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        val config = driverConfig()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Simulate two concurrent schedulers hitting the same 502 deploy blip milliseconds apart.
        ServerHealthMonitor.recordFailure(context, config.endpointUrl, "HTTP 502", config, nowMs = 100_000L)
        ServerHealthMonitor.recordFailure(context, config.endpointUrl, "HTTP 502", config, nowMs = 100_250L)

        assertEquals(
            "Back-to-back failures within the debounce window must not double-count into an alarm",
            1,
            ServerHealthMonitor.healthState.value.consecutiveFailures
        )
        assertFalse(ServerHealthMonitor.healthState.value.isAlertActive)
        assertNull(
            "Disconnect alarm must not fire on a single transient blip",
            shadowOf(manager).getNotification(ServerHealthNotifier.NOTIFICATION_ID_HEALTH_ALERT)
        )

        // A genuinely distinct later failure after the debounce window DOES reach threshold and alert.
        ServerHealthMonitor.recordFailure(context, config.endpointUrl, "HTTP 502", config, nowMs = 160_000L)
        assertEquals(2, ServerHealthMonitor.healthState.value.consecutiveFailures)
        assertTrue(ServerHealthMonitor.healthState.value.isAlertActive)
    }

    @Test
    fun continuousFailuresEveryTenSecondsStillTriggerAlertOnceDebounceWindowElapses() {
        assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        val config = driverConfig()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Failures at t=0, 10s, 20s belong to the first 30s incident window -> 1 failure, no alert yet.
        ServerHealthMonitor.recordFailure(context, config.endpointUrl, "HTTP 502", config, nowMs = 100_000L)
        ServerHealthMonitor.recordFailure(context, config.endpointUrl, "HTTP 502", config, nowMs = 110_000L)
        ServerHealthMonitor.recordFailure(context, config.endpointUrl, "HTTP 502", config, nowMs = 120_000L)
        assertEquals(1, ServerHealthMonitor.healthState.value.consecutiveFailures)
        assertFalse(ServerHealthMonitor.healthState.value.isAlertActive)

        // At t=30s (130_000L), the fixed 30s window from the first counted failure has elapsed ->
        // must increment to 2 and fire the alert instead of starving forever.
        ServerHealthMonitor.recordFailure(context, config.endpointUrl, "HTTP 502", config, nowMs = 130_000L)
        assertEquals(2, ServerHealthMonitor.healthState.value.consecutiveFailures)
        assertTrue(ServerHealthMonitor.healthState.value.isAlertActive)
        assertNotNull(shadowOf(manager).getNotification(ServerHealthNotifier.NOTIFICATION_ID_HEALTH_ALERT))
    }

    @Test
    fun serviceStartWhilePeriodicMonitorAlreadyActiveDoesNotRestartAndBurstHeartbeat() {
        val controller = Robolectric.buildService(SmsForwarderService::class.java).create()
        val service = controller.get()

        // Starting the service twice in a row (as HeartbeatAlarmReceiver does every 5 minutes)
        // must keep the existing periodic monitor alive instead of cancelling and re-launching
        // an immediate duplicate heartbeat tick.
        val ticks = AtomicInteger(0)
        ServerHealthMonitor.startPeriodicMonitoring(
            context = context,
            configProvider = { driverConfig() },
            client = SmsForwarderClient(),
            onPeriodicTick = { ticks.incrementAndGet() }
        )
        val initialJob = ServerHealthMonitor.currentPeriodicJob()
        assertNotNull(initialJob)
        assertTrue(ServerHealthMonitor.isPeriodicMonitoringActive())
        service.onStartCommand(Intent(context, SmsForwarderService::class.java).setAction(SmsForwarderService.ACTION_START), 0, 1)
        assertSame(
            "Repeated service starts must keep the existing periodic monitor job instead of cancelling and re-firing immediately",
            initialJob,
            ServerHealthMonitor.currentPeriodicJob()
        )
        assertTrue(ServerHealthMonitor.isPeriodicMonitoringActive())
    }

    @Test
    fun http502MessageIsDistinctFromOtpStorage503Message() = runBlocking {
        val config = driverConfig()
        fun clientWithCode(code: Int) = SmsForwarderClient(
            OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("Error")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }.build(),
            appContext = context
        )

        val res502 = clientWithCode(502).checkHealth(config)
        val res503 = clientWithCode(503).checkHealth(config)

        assertFalse(res502.isSuccess)
        assertFalse(res503.isSuccess)
        assertTrue("502 should mention gateway/restart, not OTP storage: ${res502.errorMessage}",
            res502.errorMessage.orEmpty().contains("502"))
        assertTrue("503 should retain OTP storage / service unavailable meaning: ${res503.errorMessage}",
            res503.errorMessage.orEmpty().contains("ذخیره‌سازی OTP"))
    }

    @Test
    fun smsProbeReceiptPollsLongEnoughForCarrierAndHubLatency() = runBlocking {
        assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        val polls = AtomicInteger(0)
        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            val ts = body.getLong("probe_timestamp")
            val attempt = polls.incrementAndGet()
            // Simulate realistic GSM + Hub latency: pending for first 8 polls, then confirmed on poll 9.
            val responseJson = if (attempt < 9) {
                """{"success":true,"status":"probe_pending"}"""
            } else {
                """{"success":true,"status":"probe_received","phone":"$driverPhone","probe_timestamp":$ts,"via":"sms_gateway","received_at":1798049067.0}"""
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient, appContext = context), context)
        repository.saveConfig(driverConfig())

        val result = repository.testDriverSmsRoute(pollDelayMs = 1L, maxPolls = 20, totalTimeoutMs = 5_000L)
        assertEquals(DriverSmsProbeResult.CONFIRMED, result)
        assertEquals(9, polls.get())
        assertTrue(
            "Default probe polling window must cover at least 60s of real GSM+Hub delivery latency",
            SmsForwardRepository.DEFAULT_SMS_PROBE_TIMEOUT_MS >= 60_000L &&
                SmsForwardRepository.DEFAULT_SMS_PROBE_MAX_POLLS * SmsForwardRepository.DEFAULT_SMS_PROBE_POLL_DELAY_MS >= 60_000L
        )
    }

    @Test
    fun smsProbeContinuesPollingThroughTransientNetworkAnd502Errors() = runBlocking {
        assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        val polls = AtomicInteger(0)
        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            val ts = body.getLong("probe_timestamp")
            when (polls.incrementAndGet()) {
                1 -> throw java.io.IOException("Transient cellular drop")
                2 -> Response.Builder()
                    .request(request).protocol(Protocol.HTTP_1_1)
                    .code(502).message("Bad Gateway")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
                else -> Response.Builder()
                    .request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body("""{"success":true,"status":"probe_received","phone":"$driverPhone","probe_timestamp":$ts,"via":"sms_gateway","received_at":1798049067.0}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()

        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient, appContext = context), context)
        repository.saveConfig(driverConfig())

        val result = repository.testDriverSmsRoute(pollDelayMs = 1L, maxPolls = 10, totalTimeoutMs = 5_000L)
        assertEquals(DriverSmsProbeResult.CONFIRMED, result)
        assertEquals(3, polls.get())
    }

    @Test
    fun driverHeartbeatFallsBackToSmsHealthCheckWhenHttpTransportFails() = runBlocking {
        assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        shadowOf(modem()).clearLastSentTextMessageParams()
        val config = driverConfig()
        val httpClient = OkHttpClient.Builder().addInterceptor {
            throw java.io.IOException("Network unreachable: mobile data off")
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient, appContext = context), context)
        repository.saveConfig(config)
        com.example.utils.DriverSmsSubscription.remember(context, driverPhone, "SIM 2 (Sub #17)")

        val result = repository.performHeartbeatAndCommandPoll()

        assertFalse("HTTP heartbeat itself still failed", result.isSuccess)
        val sent = shadowOf(modem()).lastSentTextMessageParams
        assertNotNull("Offline driver must fall back to a signed SMS HEALTH_CHECK via the hub", sent)
        assertTrue(
            "SMS liveness must go to a configured hub number",
            sent!!.destinationAddress in setOf(config.fallbackServerPhoneNumber, config.hubIrancellPhoneNumber)
        )
        val frame = requireNotNull(com.example.utils.SmsFallbackEnvelope.parse(sent.text))
        assertEquals("HEALTH_CHECK", frame.code)
        assertEquals(driverPhone, frame.phone)
    }

    @Test
    fun driverHeartbeatSmsLivenessIsThrottledWithinWindow() = runBlocking {
        assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        shadowOf(modem()).clearLastSentTextMessageParams()
        val httpClient = OkHttpClient.Builder().addInterceptor {
            throw java.io.IOException("Network unreachable: mobile data off")
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient, appContext = context), context)
        repository.saveConfig(driverConfig())
        com.example.utils.DriverSmsSubscription.remember(context, driverPhone, "SIM 2 (Sub #17)")

        repository.performHeartbeatAndCommandPoll()
        assertNotNull(shadowOf(modem()).lastSentTextMessageParams)

        shadowOf(modem()).clearLastSentTextMessageParams()
        repository.performHeartbeatAndCommandPoll()
        assertNull(
            "A second SMS liveness within the 24h window must not consume GSM credit again",
            shadowOf(modem()).lastSentTextMessageParams
        )

        // Still throttled 23 hours after the first dispatch (daily cap = 1 SMS / 24h).
        val prefs = context.getSharedPreferences("barpro_driver_health", android.content.Context.MODE_PRIVATE)
        val now = com.example.network.ServerClock.calibratedNow(context)
        prefs.edit().putLong("last_modem_dispatch_ms", now - 23 * 60 * 60_000L).commit()
        shadowOf(modem()).clearLastSentTextMessageParams()
        repository.performHeartbeatAndCommandPoll()
        assertNull(
            "SMS liveness must stay throttled 23 hours after previous dispatch",
            shadowOf(modem()).lastSentTextMessageParams
        )

        // Allowed again once the 24-hour window elapses.
        prefs.edit().putLong("last_modem_dispatch_ms", now - 24 * 60 * 60_000L - 1_000L).commit()
        shadowOf(modem()).clearLastSentTextMessageParams()
        repository.performHeartbeatAndCommandPoll()
        assertNotNull(
            "SMS liveness must be sent again after 24 hours have elapsed",
            shadowOf(modem()).lastSentTextMessageParams
        )
    }

    @Test
    fun driverHeartbeatDoesNotSendSmsWhenHttpReturnsServerError() = runBlocking {
        assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        shadowOf(modem()).clearLastSentTextMessageParams()
        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(503).message("Service Unavailable")
                .body("""{"detail":"OTP storage unavailable"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient, appContext = context), context)
        repository.saveConfig(driverConfig())
        com.example.utils.DriverSmsSubscription.remember(context, driverPhone, "SIM 2 (Sub #17)")

        val result = repository.performHeartbeatAndCommandPoll()

        assertFalse(result.isSuccess)
        assertEquals(503, result.httpCode)
        assertNull(
            "HTTP 5xx proves IP connectivity exists and must not spend a paid SMS",
            shadowOf(modem()).lastSentTextMessageParams
        )
    }

    @Test
    fun driverHeartbeatDoesNotSendSmsWhenHttpSucceeds() = runBlocking {
        assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        shadowOf(modem()).clearLastSentTextMessageParams()
        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"success":true,"status":"ready"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient, appContext = context), context)
        repository.saveConfig(driverConfig())
        com.example.utils.DriverSmsSubscription.remember(context, driverPhone, "SIM 2 (Sub #17)")

        val result = repository.performHeartbeatAndCommandPoll()

        assertTrue(result.errorMessage, result.isSuccess)
        assertNull(
            "Successful HTTP heartbeat must not spend a paid SMS",
            shadowOf(modem()).lastSentTextMessageParams
        )
    }
}
