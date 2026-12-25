package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.crypto.AesEncryptionUtils
import com.example.crypto.SecureStorageManager
import com.example.data.local.AppDatabase
import com.example.data.model.AuthType
import com.example.data.model.ForwardConfig
import com.example.data.model.ForwardLog
import com.example.data.model.ForwardStatus
import com.example.data.model.SmsType
import com.example.data.repository.SmsForwardRepository
import com.example.network.BarProContract
import com.example.network.ServerHealthMonitor
import com.example.network.SmsForwarderClient
import com.example.service.SmsResultReceiver
import com.example.utils.SmsDispatch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSmsManager
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Unit tests validating driver forwarding strategy:
 * 1. HTTP POST forwarding with X-Webhook-Token header and JSON payload for incoming OTP SMS.
 * 2. Graceful cellular GSM relay fallback upon HTTP network failure.
 * 3. Periodic cellular health checks bypassing HTTP calls and routing directly to SMS modem.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DriverForwardingStrategyTest {

    @get:Rule
    val secureStorage = SecureStorageTestRule()

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private val callbackReceiver = SmsResultReceiver()
    private val webhookToken = "a".repeat(64)
    private val driverPhone = "09120000001"
    private val hubMci = "09120000002"
    private val hubIrancell = "09350000003"
    private val endpointUrl = "http://87.107.160.251/api/v1/otp/sms-forwarder/$driverPhone"

    private fun modem(): SmsManager = if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(SmsManager::class.java).createForSubscriptionId(17)
    } else {
        @Suppress("DEPRECATION")
        SmsManager.getSmsManagerForSubscriptionId(17)
    }

    private val baseConfig = ForwardConfig(
        isMasterEnabled = true,
        userConsentGiven = true,
        setupCompleted = true,
        allowCleartextTransport = true,
        primarySmsRelayEnabled = true,
        enableSmsFallback = true,
        driverPhone = driverPhone,
        authType = AuthType.CUSTOM_HEADER,
        authHeaderKey = BarProContract.TOKEN_HEADER,
        authHeaderValue = webhookToken,
        forwarderSecret = webhookToken,
        endpointUrl = endpointUrl,
        fallbackServerPhoneNumber = hubMci,
        hubIrancellPhoneNumber = hubIrancell
    )

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        val filter = IntentFilter().apply {
            addAction(SmsDispatch.ACTION_SENT)
            addAction(SmsDispatch.ACTION_DELIVERED)
        }
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        ContextCompat.registerReceiver(context, callbackReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        shadowOf(context).grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        shadowOf(modem()).clearLastSentTextMessageParams()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    }

    @After
    fun tearDown() {
        try {
            context.unregisterReceiver(callbackReceiver)
        } catch (_: Exception) {}
        db.close()
    }

    private suspend fun insertEncryptedLog(
        sender: String = "20007777",
        rawMessage: String = "کد ورود به سامانه بارپرو: 789123",
        recipient: String = driverPhone
    ): Long {
        val outboxKey = SecureStorageManager.getInstance(context).getOrCreateOutboxKey()
        val encrypted = AesEncryptionUtils.encrypt(rawMessage, outboxKey)
        return db.forwardLogDao().insertLog(
            ForwardLog(
                sender = sender,
                messageBody = "کد ورود به سامانه بارپرو: ***",
                recipientPhone = recipient,
                receivedTimestamp = System.currentTimeMillis(),
                smsType = SmsType.UTCMS_OTP,
                simSlot = "SIM 2 (Sub #17)",
                encryptedBody = "v2:${encrypted.iv}:${encrypted.ciphertext}"
            )
        )
    }

    @Test
    fun testHttpForwardingAttachesWebhookTokenHeaderAndSucceeds() = runBlocking {
        val capturedHeader = AtomicReference<String?>()
        val capturedUrl = AtomicReference<String?>()
        val requestIntercepted = AtomicBoolean(false)

        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                capturedHeader.set(request.header("X-Webhook-Token"))
                capturedUrl.set(request.url.toString())
                requestIntercepted.set(true)
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"success":true,"status":"success","otp_detected":true}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient), context)
        repository.saveConfig(baseConfig)

        val logId = insertEncryptedLog()
        val result = repository.transmitPendingLog(logId)

        assertTrue("HTTP forward should succeed with 200 response: ${result.errorMessage}", result.isSuccess)
        assertTrue("HTTP request should be intercepted", requestIntercepted.get())
        assertEquals("X-Webhook-Token must match configured secret", webhookToken, capturedHeader.get())
        assertNotNull(capturedUrl.get())
        assertTrue("Request URL should target endpoint", capturedUrl.get()!!.contains("/api/v1/otp/sms-forwarder"))
        assertEquals(endpointUrl, capturedUrl.get())

        val updatedLog = db.forwardLogDao().getLogById(logId)
        assertNotNull(updatedLog)
        assertEquals("Log status must be SUCCESS", ForwardStatus.SUCCESS, updatedLog!!.status)
    }

    @Test
    fun testHttpFailureTriggersGracefulCellularGsmRelayFallback() = runBlocking {
        val httpAttempted = AtomicBoolean(false)

        val failingClient = OkHttpClient.Builder()
            .addInterceptor { _ ->
                httpAttempted.set(true)
                throw IOException("Network unreachable: simulated offline connection")
            }
            .build()

        val repository = SmsForwardRepository(db, SmsForwarderClient(failingClient), context)
        repository.saveConfig(baseConfig)

        val logId = insertEncryptedLog()
        val result = repository.transmitPendingLog(logId)

        assertTrue("HTTP request must be attempted first", httpAttempted.get())
        if (BuildConfig.APP_ROLE == "HUB") {
            assertFalse("Hub must retain failure rather than recursively relay to itself", result.isSuccess)
            assertNull("Hub must not dispatch a driver relay", shadowOf(modem()).lastSentTextMessageParams)
            return@runBlocking
        }
        assertTrue("GSM fallback transmission must report success when handed to modem: ${result.errorMessage}", result.isSuccess)

        val updatedLog = db.forwardLogDao().getLogById(logId)
        assertNotNull(updatedLog)
        assertEquals("Status must transition to SMS_DISPATCHED", ForwardStatus.SMS_DISPATCHED, updatedLog!!.status)

        val lastSent = shadowOf(modem()).lastSentTextMessageParams
        assertNotNull("Modem should have received the fallback SMS", lastSent)
        assertEquals("Fallback SMS should be addressed to MCI hub for 0912 driver", hubMci, lastSent!!.destinationAddress)
        assertTrue("Fallback SMS payload must start with BP1# signature prefix", lastSent.text.startsWith("BP1#$driverPhone#"))
        assertTrue("Fallback SMS payload must contain extracted OTP 789123", lastSent.text.contains("789123"))
    }

    @Test
    fun periodicHealthUsesAuthenticatedHttpWithoutSendingSms() = runBlocking {
        val healthRequests = AtomicInteger()
        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(webhookToken, request.header(BarProContract.TOKEN_HEADER))
            healthRequests.incrementAndGet()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"success":true,"status":"ready"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient), context)
        repository.saveConfig(baseConfig)
        com.example.utils.DriverSmsSubscription.remember(context, driverPhone, "SIM 2 (Sub #17)")

        val result = repository.performHeartbeatAndCommandPoll()

        assertNull("A periodic health check must not hand a paid SMS to the modem", shadowOf(modem()).lastSentTextMessageParams)
        assertEquals(1, healthRequests.get())
        assertTrue(result.errorMessage, result.isSuccess)
    }

    @Test
    fun automaticHealthFallsBackToSmsHealthCheckWhenHttpTransportFails() = runBlocking {
        org.junit.Assume.assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        val httpAttempts = AtomicInteger()
        val httpClient = OkHttpClient.Builder().addInterceptor {
            httpAttempts.incrementAndGet()
            throw IOException("Network unreachable: mobile data off")
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient), context)
        repository.saveConfig(baseConfig)
        com.example.utils.DriverSmsSubscription.remember(context, driverPhone, "SIM 2 (Sub #17)")

        val result = repository.performHeartbeatAndCommandPoll()

        // HTTP heartbeat itself failed, but presence must survive on the GSM
        // path: one throttled signed HEALTH_CHECK envelope to the hub.
        val sent = shadowOf(modem()).lastSentTextMessageParams
        assertNotNull("Transport failure must fall back to SMS HEALTH_CHECK liveness", sent)
        assertEquals(hubMci, sent!!.destinationAddress)
        assertEquals("HEALTH_CHECK", com.example.utils.SmsFallbackEnvelope.parse(sent.text)?.code)
        assertEquals(1, httpAttempts.get())
        assertFalse(result.isSuccess)
    }

    @Test
    fun checkingServerHealthManuallyDoesNotSendSms() = runBlocking {
        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"success":true,"status":"ready"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient), context)
        repository.saveConfig(baseConfig)
        com.example.utils.DriverSmsSubscription.remember(context, driverPhone, "SIM 2 (Sub #17)")

        val state = repository.checkServerHealth(context)

        assertNull("Checking the server is separate from a paid SMS test", shadowOf(modem()).lastSentTextMessageParams)
        assertEquals(com.example.network.ServerHealthStatus.CONNECTED, state.status)
    }

    @Test
    fun failedAutomaticDriverTriggersRetryImmediatelyAndManualRefreshStillChecks() = runBlocking {
        org.junit.Assume.assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        ServerHealthMonitor.reset()
        val requests = AtomicInteger()
        val httpClient = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw IOException("Server unreachable")
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient), context)
        repository.saveConfig(baseConfig)

        repository.performHeartbeatAndCommandPoll()
        repository.performHeartbeatAndCommandPoll()

        // Only a successful ping coalesces: a failure stays retryable at once
        // instead of suppressing the next automatic heartbeat for 30 seconds,
        // while rapid back-to-back failures within the debounce window count
        // as a single outage incident in ServerHealthMonitor.
        assertEquals("A failed automatic check must not suppress the next attempt", 2, requests.get())
        assertEquals(1, ServerHealthMonitor.healthState.value.consecutiveFailures)
        repository.checkServerHealth(context)
        assertEquals("The user can still explicitly refresh", 3, requests.get())
    }

    @Test
    fun outboxRecoveryDoesNotResendHealthSmsFromAnOlderVersion() = runBlocking {
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { _ ->
                throw AssertionError("An old heartbeat must not be forwarded over HTTP")
            }
            .build()

        val repository = SmsForwardRepository(db, SmsForwarderClient(httpClient), context)
        repository.saveConfig(baseConfig)

        val logId = insertEncryptedLog(
            sender = "HEARTBEAT",
            rawMessage = "HEALTH_CHECK"
        )

        val result = repository.transmitPendingLog(logId)

        assertNull("An old heartbeat must not be handed to the modem", shadowOf(modem()).lastSentTextMessageParams)
        assertFalse(result.isSuccess)
        assertFalse(result.isRetryable)
        assertEquals(ForwardStatus.SKIPPED, db.forwardLogDao().getLogById(logId)?.status)
    }

    @Test
    fun coordinatedSenderAndUnambiguousOtpGuardPreventsPaidSmsDrain() = runBlocking {
        val httpAttempts = AtomicInteger(0)
        val failingClient = OkHttpClient.Builder().addInterceptor {
            httpAttempts.incrementAndGet()
            throw IOException("Offline")
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(failingClient), context)
        repository.saveConfig(baseConfig.copy(filterUtcmsOnly = false))

        // 1. Uncoordinated sender with 6-digit code must never send HTTP or GSM SMS on DRIVER
        val unlisted = repository.processIncomingSms("09129991111", "کد تایید: 654321", System.currentTimeMillis(), "SIM 2 (Sub #17)")

        val ambiguous = repository.processIncomingSms("7777000982", "شماره بارنامه 54321 ثبت شد", System.currentTimeMillis(), "SIM 2 (Sub #17)")
        assertEquals(ForwardStatus.SKIPPED, ambiguous.status)
        val invalidLength = repository.processIncomingSms("7777000982", "کد ورود: 5432", System.currentTimeMillis(), "SIM 2 (Sub #17)")
        assertEquals(ForwardStatus.SKIPPED, invalidLength.status)
        // Hub is a pure relay and captures any sender; the whitelist gates DRIVER only.
        if (BuildConfig.APP_ROLE == "DRIVER") {
            assertEquals(ForwardStatus.SKIPPED, unlisted.status)
            assertEquals(0, httpAttempts.get())
        } else {
            assertNotEquals("Hub must relay an uncoordinated sender", ForwardStatus.SKIPPED, unlisted.status)
        }
        assertNull("Uncoordinated senders and malformed codes must not consume GSM credit", shadowOf(modem()).lastSentTextMessageParams)

        // 3. Coordinated sender with standalone 6-digit numeric code forwards normally
        val sixDigit = repository.processIncomingSms("7777000982", "سامانه بارنامه: 833282", System.currentTimeMillis(), "SIM 2 (Sub #17)")
        if (BuildConfig.APP_ROLE == "DRIVER") {
            assertEquals(ForwardStatus.SMS_DISPATCHED, sixDigit.status)
            assertTrue(shadowOf(modem()).lastSentTextMessageParams!!.text.contains("833282"))
        }
    }

    @Test fun contextualFiveDigitOtpReachesHttp() = runBlocking {
        val repository = SmsForwardRepository(db, SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"success":true,"status":"success","otp_detected":true}""".toResponseBody()).build()
        }.build()), context)
        repository.saveConfig(baseConfig)

        val log = repository.processIncomingSms("7777000982", "کد ورود بارنامه: ۵۴۳۲۱", System.currentTimeMillis(), "SIM 2 (Sub #17)")

        assertEquals(ForwardStatus.SUCCESS, log.status)
        assertNull(shadowOf(modem()).lastSentTextMessageParams)
    }

    @Test fun permanentRejectionDoesNotSendPaidSms() = runBlocking {
        for (status in listOf(401, 403, 409, 410, 422)) {
            val repository = SmsForwardRepository(db, SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("Rejected")
                    .body("{}".toResponseBody()).build()
            }.build()), context)
            repository.saveConfig(baseConfig)
            val id = insertEncryptedLog()

            val result = repository.transmitPendingLog(id)

            assertEquals(status, result.httpStatusCode)
            assertNull("No SMS after HTTP $status", shadowOf(modem()).lastSentTextMessageParams)
            assertEquals(ForwardStatus.SKIPPED, repository.getLogById(id)?.status)
        }
    }

    @Test fun httpAndGsmUseTheSameSelectedCodeAndSourceTime() = runBlocking {
        org.junit.Assume.assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        val payload = AtomicReference<org.json.JSONObject>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            payload.set(org.json.JSONObject(okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()))
            throw IOException("Fixture offline after writing request")
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(transport), context)
        repository.saveConfig(baseConfig.copy(maxRetries = 0))
        val id = insertEncryptedLog(rawMessage = "کد ثبت: ۴۳۲۱؛ کد ورود: ۵۴۳۲۱")
        val stamp = requireNotNull(repository.getLogById(id)).receivedTimestamp

        repository.transmitPendingLog(id)

        assertEquals("کد ورود: 54321", payload.get().getString("text"))
        assertEquals(stamp, payload.get().getLong("timestamp"))
        val frame = requireNotNull(com.example.utils.SmsFallbackEnvelope.parse(shadowOf(modem()).lastSentTextMessageParams.text))
        assertEquals("54321", frame.code)
        assertEquals(stamp, frame.timestampMs)
    }

    @Test fun stopSavedWhileRoomStillEnabledPreventsPaidFallback() = runBlocking {
        org.junit.Assume.assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        val repository = SmsForwardRepository(db, SmsForwarderClient(OkHttpClient.Builder().addInterceptor {
            com.example.enrollment.DriverActivationRuntime.get(context).stopBackgroundRecovery()
            throw IOException("Fixture connection lost")
        }.build()), context)
        repository.saveConfig(baseConfig.copy(maxRetries = 0))
        val id = insertEncryptedLog()

        try {
            repository.transmitPendingLog(id)
        } catch (_: kotlinx.coroutines.CancellationException) {
            // A revoked attempt may leave its existing outbox row for the stopped owner.
        }

        assertTrue(repository.getConfig().isMasterEnabled)
        assertNull(shadowOf(modem()).lastSentTextMessageParams)
        assertEquals(ForwardStatus.PENDING, repository.getLogById(id)?.status)
    }

    @Test fun slowErrorBodyCannotTurnRejectionOrRateLimitIntoPaidFallback() = runBlocking {
        org.junit.Assume.assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        val results = mutableListOf<Pair<Int?, ForwardStatus?>>()
        for (status in listOf(401, 429)) {
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
                val release = java.util.concurrent.CountDownLatch(1)
                server.soTimeout = 5_000
                val peer = kotlin.concurrent.thread(isDaemon = true) {
                    runCatching {
                        server.accept().use { socket ->
                            socket.getOutputStream().apply {
                                write("HTTP/1.1 $status Rejected\r\nContent-Length: 50\r\n\r\n".toByteArray())
                                flush()
                            }
                            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        }
                    }
                }
                try {
                    val repository = SmsForwardRepository(db, SmsForwarderClient(), context)
                    repository.saveConfig(baseConfig.copy(endpointUrl =
                        "http://127.0.0.1:${server.localPort}/api/v1/otp/sms-forwarder/$driverPhone"))
                    val id = insertEncryptedLog()
                    val result = repository.transmitPendingLog(id, fastTimeoutMs = 4_000)
                    results += result.httpStatusCode to repository.getLogById(id)?.status
                } finally {
                    release.countDown()
                    server.close()
                    peer.join(1_000)
                }
            }
        }
        assertEquals(listOf(401 to ForwardStatus.SKIPPED, 429 to ForwardStatus.FAILED), results)
        assertNull(shadowOf(modem()).lastSentTextMessageParams)
    }

    @Test fun rateLimitLeavesTheOutboxForTheScheduledRetry() = runBlocking {
        org.junit.Assume.assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        val attempts = AtomicInteger()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            if (attempts.incrementAndGet() > 1) throw IOException("Later network failure must not hide rate limiting")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("Rate limited")
                .body("{}".toResponseBody()).build()
        }.build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(transport), context)
        repository.saveConfig(baseConfig.copy(maxRetries = 1))
        val id = insertEncryptedLog()

        val result = repository.transmitPendingLog(id)

        assertEquals(429, result.httpStatusCode)
        assertTrue(result.isRetryable)
        assertEquals(1, attempts.get())
        assertEquals(ForwardStatus.FAILED, repository.getLogById(id)?.status)
        assertNull(shadowOf(modem()).lastSentTextMessageParams)
    }

    @Test fun silentHttpLeavesTimeForBoundedGsmFallback() = runBlocking {
        org.junit.Assume.assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val reached = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            server.soTimeout = 7_000
            val silent = kotlin.concurrent.thread(isDaemon = true) {
                runCatching { server.accept().use { reached.countDown(); release.await(7, java.util.concurrent.TimeUnit.SECONDS) } }
            }
            try {
                val repository = SmsForwardRepository(db, SmsForwarderClient(), context)
                repository.saveConfig(baseConfig.copy(
                    endpointUrl = "http://127.0.0.1:${server.localPort}/api/v1/otp/sms-forwarder/$driverPhone"
                ))
                val id = insertEncryptedLog()
                val stamp = requireNotNull(repository.getLogById(id)).receivedTimestamp
                val result = repository.transmitPendingLog(id, fastTimeoutMs = 4_000)
                assertEquals("HTTP must be attempted first", 0L, reached.count)
                assertTrue(result.errorMessage, result.isSuccess)
                assertEquals(ForwardStatus.SMS_DISPATCHED, repository.getLogById(id)?.status)
                val sent = requireNotNull(shadowOf(modem()).lastSentTextMessageParams)
                val frame = requireNotNull(com.example.utils.SmsFallbackEnvelope.parse(sent.text))
                assertEquals(stamp, frame.timestampMs)
            } finally {
                release.countDown()
                server.close()
                silent.join(1000)
            }
        }
    }

    @Test fun sameTextAtTwoCarrierTimesCreatesTwoEvents() = runBlocking {
        val posts = AtomicInteger()
        val repository = SmsForwardRepository(db, SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
            posts.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"success":true,"status":"success","otp_detected":true}""".toResponseBody()).build()
        }.build()), context)
        repository.saveConfig(baseConfig)
        val firstTime = System.currentTimeMillis() - 2_000L
        val body = "کد ورود بارنامه: 764291"

        val first = repository.processIncomingSms("20007777", body, firstTime, "SIM 2 (Sub #17)")
        val second = repository.processIncomingSms("20007777", body, firstTime + 1_000L, "SIM 2 (Sub #17)")
        val repeated = repository.processIncomingSms("20007777", body, firstTime + 1_000L, "SIM 2 (Sub #17)")

        assertNotEquals(first.id, second.id)
        assertEquals(second.id, repeated.id)
        assertEquals(2, posts.get())
    }
}
