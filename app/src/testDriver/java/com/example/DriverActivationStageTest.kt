package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.ForwardConfig
import com.example.data.repository.SmsForwardRepository
import com.example.enrollment.DriverActivationStage
import com.example.enrollment.DriverActivationStageStore
import com.example.enrollment.EnrollmentCredentials
import com.example.enrollment.EnrollmentStatus
import com.example.network.ServerHealthMonitor
import com.example.network.ServerHealthState
import com.example.network.ServerHealthStatus
import com.example.network.SmsForwarderClient
import com.example.network.driverHealthProfileId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DriverActivationStageTest {
    @get:Rule val secureStorage = SecureStorageTestRule()

    private lateinit var context: Application
    private var clock = 1_000_000L

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("barpro_device_identity", Context.MODE_PRIVATE).edit().clear().commit()
        resetHealthMonitor()
    }

    @After fun tearDown() {
        context.getSharedPreferences("barpro_device_identity", Context.MODE_PRIVATE).edit().clear().commit()
        resetHealthMonitor()
    }

    private fun resetHealthMonitor() {
        val field = ServerHealthMonitor::class.java.getDeclaredField("_healthState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(ServerHealthMonitor) as kotlinx.coroutines.flow.MutableStateFlow<ServerHealthState>).value =
            ServerHealthState()
    }

    @Test fun stageStoreDistinguishesAllEightStagesAndSurvivesRestart() {
        val store = DriverActivationStageStore(context) { clock }
        val fresh = store.deriveSnapshot(ForwardConfig(), ServerHealthState(), EnrollmentStatus.IDLE)
        assertEquals(DriverActivationStage.UNOBSERVED, fresh.stage)

        val pendingBootstrap = JSONObject()
            .put("phone", "09120000001")
            .put("device_id", "synthetic-device")
            .put("nonce", "n".repeat(43))
            .put("expires_at", clock + 60_000L)
            .put("sent", true)
            .toString()
        val pending = store.deriveSnapshot(
            ForwardConfig(),
            ServerHealthState(),
            EnrollmentStatus.IDLE,
            pendingBootstrapJson = pendingBootstrap
        )
        assertEquals(DriverActivationStage.PENDING_HUB_PROOF, pending.stage)

        val throttledBootstrap = JSONObject(pendingBootstrap).put("throttled_until", clock + 30_000L).toString()
        val throttled = store.deriveSnapshot(
            ForwardConfig(),
            ServerHealthState(),
            EnrollmentStatus.IDLE,
            pendingBootstrapJson = throttledBootstrap
        )
        assertEquals(DriverActivationStage.THROTTLED_OR_UNAVAILABLE, throttled.stage)

        store.updateTrace {
            it.copy(
                lastStage = DriverActivationStage.UNMATCHED_REGISTRATION,
                lastFailureCategory = "unmatched_registration",
                lastMessage = DriverActivationStageStore.sanitizeMessageForStage("شماره 09120000001 با توکن ${"a".repeat(40)} رد شد")
            )
        }
        val reloadedStore = DriverActivationStageStore(context) { clock }
        val unmatched = reloadedStore.deriveSnapshot(ForwardConfig(), ServerHealthState(), EnrollmentStatus.IDLE)
        assertEquals(DriverActivationStage.UNMATCHED_REGISTRATION, unmatched.stage)
        assertFalse(unmatched.detail.contains("09120000001"))
        assertFalse(unmatched.detail.contains("a".repeat(32)))

        store.updateTrace { it.copy(lastStage = DriverActivationStage.EXPLICIT_STOP, firstAttemptAtMs = 500_000L) }
        val stopped = store.deriveSnapshot(
            ForwardConfig(),
            ServerHealthState(),
            EnrollmentStatus.IDLE,
            activationStopped = true
        )
        assertEquals(DriverActivationStage.EXPLICIT_STOP, stopped.stage)

        val grantStaged = store.deriveSnapshot(
            ForwardConfig(),
            ServerHealthState(),
            EnrollmentStatus.NEEDS_PERMISSIONS,
            pendingEnrollmentJson = "{}"
        )
        assertEquals(DriverActivationStage.GRANT_WITHOUT_HEALTH, grantStaged.stage)

        val enrolled = ForwardConfig(
            driverPhone = "09120000001",
            setupCompleted = true,
            isMasterEnabled = true,
            userConsentGiven = true
        )
        val grantNoHealth = store.deriveSnapshot(enrolled, ServerHealthState(), EnrollmentStatus.ACTIVE)
        assertEquals(DriverActivationStage.GRANT_WITHOUT_HEALTH, grantNoHealth.stage)
        val profileId = driverHealthProfileId(enrolled)

        val ready = store.deriveSnapshot(
            enrolled,
            ServerHealthState(status = ServerHealthStatus.CONNECTED, lastSuccessTimestamp = clock - 5_000L, driverProfileId = profileId),
            EnrollmentStatus.ACTIVE
        )
        assertEquals(DriverActivationStage.READY, ready.stage)

        clock += 1_300_000L
        val stale = DriverActivationStageStore(context) { clock }.deriveSnapshot(
            enrolled,
            ServerHealthState(status = ServerHealthStatus.CONNECTED, lastSuccessTimestamp = 995_000L, driverProfileId = profileId),
            EnrollmentStatus.ACTIVE
        )
        assertEquals(DriverActivationStage.STALE, stale.stage)

        val disconnected = DriverActivationStageStore(context) { clock }.deriveSnapshot(
            enrolled,
            ServerHealthState(status = ServerHealthStatus.DISCONNECTED, lastErrorMessage = "خطای شبکه", driverProfileId = profileId),
            EnrollmentStatus.ACTIVE
        )
        assertEquals(DriverActivationStage.STALE, disconnected.stage)

        val enrolledStopped = store.deriveSnapshot(
            enrolled.copy(isMasterEnabled = false, userConsentGiven = false),
            ServerHealthState(status = ServerHealthStatus.CONNECTED, lastSuccessTimestamp = clock),
            EnrollmentStatus.IDLE
        )
        assertEquals(DriverActivationStage.EXPLICIT_STOP, enrolledStopped.stage)
    }

    @Test fun firstAuthenticatedHealthObservationPromotesReadyAndTracesTimings() = runBlocking {
        shadowOf(context).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS
        )
        val server = ServerSocket(0).apply { soTimeout = 4000 }
        val requests = mutableListOf<String>()
        val serverThread = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    val buf = StringBuilder()
                    while (!buf.endsWith("\r\n\r\n")) {
                        val b = input.read()
                        if (b < 0) return@use
                        buf.append(b.toChar())
                    }
                    val headerBlock = buf.toString()
                    val len = Regex("(?im)^Content-Length: (\\d+)").find(headerBlock)?.groupValues?.get(1)?.toInt() ?: 0
                    val body = ByteArray(len)
                    var read = 0
                    while (read < len) {
                        val r = input.read(body, read, len - read)
                        if (r < 0) break
                        read += r
                    }
                    requests.add(String(body, Charsets.UTF_8))
                    val resp = """{"success":true,"status":"ready","protocol":"barpro-otp-v1"}"""
                    socket.getOutputStream().apply {
                        write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${resp.length}\r\nConnection: close\r\n\r\n$resp").toByteArray())
                        flush()
                    }
                }
            }
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(db, SmsForwarderClient(appContext = context), appContext = context)
        try {
            val credentials = EnrollmentCredentials(
                driverPhone = "09120000001",
                endpointUrl = "http://127.0.0.1:${server.localPort}/api/v1/otp/sms-forwarder/09120000001",
                webhookToken = "a".repeat(64),
                hubMci = "09120000002",
                hubIrancell = "09350000003",
                driverName = "راننده تست"
            )
            repository.saveConfig(
                credentials.applyTo(ForwardConfig(), "synthetic-device").copy(allowCleartextTransport = true)
            )
            val store = DriverActivationStageStore(context)
            store.updateTrace {
                it.copy(
                    lastStage = DriverActivationStage.GRANT_WITHOUT_HEALTH,
                    firstAttemptAtMs = 1_000L,
                    grantAppliedAtMs = 2_000L
                )
            }
            val beforeHealth = store.deriveSnapshot(repository.getConfig(), ServerHealthMonitor.healthState.value, EnrollmentStatus.ACTIVE)
            assertEquals(DriverActivationStage.GRANT_WITHOUT_HEALTH, beforeHealth.stage)

            val handoffAt = System.currentTimeMillis()
            store.updateTrace { it.copy(firstHealthHandoffAtMs = handoffAt) }
            val result = repository.performAuthenticatedDriverHealthCheck(context)
            assertEquals(ServerHealthStatus.CONNECTED, result.status)
            assertTrue(result.lastSuccessTimestamp > 0L)
            store.updateTrace {
                it.copy(
                    lastStage = DriverActivationStage.READY,
                    healthProfileId = result.driverProfileId,
                    firstHealthReceiptAtMs = result.lastSuccessTimestamp,
                    lastHealthObservedAtMs = result.lastSuccessTimestamp
                )
            }

            val afterHealth = store.deriveSnapshot(repository.getConfig(), ServerHealthMonitor.healthState.value, EnrollmentStatus.ACTIVE)
            assertEquals(DriverActivationStage.READY, afterHealth.stage)
            assertNotNull(afterHealth.firstAttemptAtMs)
            assertNotNull(afterHealth.grantAppliedAtMs)
            assertNotNull(afterHealth.firstHealthHandoffAtMs)
            assertNotNull(afterHealth.firstHealthReceiptAtMs)
            assertEquals(1, requests.size)
            assertTrue(requests[0].contains("\"event\":\"HEALTH_CHECK\""))
        } finally {
            server.close()
            serverThread.join(1000)
            db.close()
        }
    }

    @Test fun aLateHealthReplyCannotConfirmAReplacementDriverProfile() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        val requestSent = CountDownLatch(1)
        val replyAllowed = CountDownLatch(1)
        val client = SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
            requestSent.countDown()
            check(replyAllowed.await(5, TimeUnit.SECONDS))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"success":true,"status":"ready"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build())
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(db, client, context)
        try {
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, driverPhone = "09120000001", authHeaderValue = "a".repeat(64)))
            val health = async(Dispatchers.Default) { runCatching { repository.performHeartbeatAndCommandPoll() } }
            try {
                assertTrue("The original profile sent a request", requestSent.await(5, TimeUnit.SECONDS))
                repository.updateConfig { it.copy(driverPhone = "09120000002") }
            } finally {
                replyAllowed.countDown()
            }
            val outcome = health.await()
            assertEquals("A stale response must not publish readiness", ServerHealthStatus.UNKNOWN,
                repository.serverHealthState.value.status)
            assertTrue(outcome.exceptionOrNull() is CancellationException)
        } finally { db.close() }
    }

    @Test fun anEarlierReceiptAndPersistedReadinessDoNotFollowAReplacementDriver() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        val client = SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"success":true,"status":"ready"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build())
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(db, client, context)
        try {
            val original = ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, driverPhone = "09120000001", authHeaderValue = "a".repeat(64))
            repository.saveConfig(original)
            val runtime = com.example.enrollment.DriverActivationRuntime.get(context)
            assertTrue(repository.performHeartbeatAndCommandPoll().isSuccess)
            assertEquals(DriverActivationStage.READY, runtime.refreshStageSnapshot(repository.getConfig()).stage)

            val replacement = repository.updateConfig { it.copy(driverPhone = "09120000002") }
            assertEquals(DriverActivationStage.GRANT_WITHOUT_HEALTH, runtime.refreshStageSnapshot(replacement).stage)
            ServerHealthMonitor.reset()
            assertEquals(DriverActivationStage.GRANT_WITHOUT_HEALTH, runtime.refreshStageSnapshot(replacement).stage)
        } finally { db.close() }
    }

    @Test fun unmatchedRegistrationIsNotShadowedByStopAfterActivateAttemptAndResetClearsPriorHealth() {
        val store = DriverActivationStageStore(context) { clock }
        store.updateTrace {
            it.copy(
                lastStage = DriverActivationStage.UNMATCHED_REGISTRATION,
                lastFailureCategory = "unmatched_registration",
                firstAttemptAtMs = clock - 1_000L,
                lastMessage = DriverActivationStageStore.sanitizeMessageForStage(
                    "شماره +989120000001 با توکن AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_- رد شد"
                )
            )
        }
        val unmatchedEvenWhenStopped = store.deriveSnapshot(
            ForwardConfig(),
            ServerHealthState(),
            EnrollmentStatus.FAILED,
            activationStopped = true
        )
        assertEquals(DriverActivationStage.UNMATCHED_REGISTRATION, unmatchedEvenWhenStopped.stage)
        assertFalse(unmatchedEvenWhenStopped.detail.contains("9120000001"))
        assertFalse(unmatchedEvenWhenStopped.detail.contains("AbCdEfGh"))

        ServerHealthMonitor.recordSuccess(context, "https://fleet.example.test/api/v1/otp/sms-forwarder/09120000001")
        assertEquals(ServerHealthStatus.CONNECTED, ServerHealthMonitor.healthState.value.status)
        ServerHealthMonitor.reset()
        assertEquals(ServerHealthStatus.UNKNOWN, ServerHealthMonitor.healthState.value.status)
        assertEquals(0L, ServerHealthMonitor.healthState.value.lastSuccessTimestamp)
    }
}
