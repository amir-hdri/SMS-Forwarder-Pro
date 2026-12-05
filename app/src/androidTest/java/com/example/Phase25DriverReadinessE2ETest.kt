package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.crypto.SecureStorageManager
import com.example.data.model.ForwardConfig
import com.example.data.repository.SmsForwardRepository
import com.example.enrollment.DriverActivationRuntime
import com.example.enrollment.DriverActivationStage
import com.example.enrollment.DriverActivationStageStore
import com.example.enrollment.DriverBootstrapWorker
import com.example.enrollment.EnrollmentCredentials
import com.example.network.ServerHealthMonitor
import com.example.network.ServerHealthState
import com.example.network.ServerHealthStatus
import com.example.service.SmsForwarderService
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Owned Android 16 emulator E2E verification for Phase 25 activation stages and authenticated health promotion. */
@RunWith(AndroidJUnit4::class)
class Phase25DriverReadinessE2ETest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = SmsForwardRepository.getInstance(context)
    private val storage get() = SecureStorageManager.getInstance(context)
    private var previousConfig: ForwardConfig? = null

    private fun shell(cmd: String) {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }

    private fun resetHealthMonitor() {
        val field = ServerHealthMonitor::class.java.getDeclaredField("_healthState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(ServerHealthMonitor) as kotlinx.coroutines.flow.MutableStateFlow<ServerHealthState>).value =
            ServerHealthState()
    }

    private fun resetDriverState() = runBlocking {
        SmsForwarderService.stopService(context)
        DriverBootstrapWorker.cancel(context)
        runCatching { androidx.work.WorkManager.getInstance(context).cancelAllWork().result.get() }
        resetHealthMonitor()
        storage.savePendingBootstrap(null)
        storage.savePendingEnrollment(null)
        storage.saveBootstrapSmsAttempt(null)
        context.getSharedPreferences("barpro_device_identity", Context.MODE_PRIVATE).edit().clear()
            .putString("enrollment_device_id", "emu-phase25-device").commit()
        DriverActivationStageStore(context).clearTrace()
        repository.saveConfig(ForwardConfig(isMasterEnabled = false, userConsentGiven = false))
        DriverActivationRuntime::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }

    private fun resetRuntimeInstance() {
        DriverBootstrapWorker.cancel(context)
        DriverActivationRuntime::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }

    @Before fun setUp() {
        assumeTrue(BuildConfig.APP_ROLE == "DRIVER")
        shell("am force-stop com.android.settings")
        shell("dumpsys deviceidle whitelist +${context.packageName}")
        shell("svc wifi enable")
        shell("svc data enable")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        for (perm in listOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.READ_PHONE_STATE
        )) {
            shell("pm grant ${context.packageName} $perm")
        }
        previousConfig = runBlocking { repository.getConfig() }
        resetDriverState()
    }

    @After fun tearDown() {
        shell("svc wifi enable")
        shell("svc data enable")
        resetDriverState()
        previousConfig?.let { runBlocking { repository.saveConfig(it) } }
    }

    private fun waitForStageTitle(expectedSubstring: String, timeoutMs: Long = 10_000L) {
        compose.waitUntil(timeoutMs) {
            runCatching {
                compose.onAllNodesWithTag("activation_stage_title").fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false)
        }
        compose.onNodeWithTag("activation_stage_card").performScrollTo()
        compose.onNodeWithTag("activation_stage_title").assertTextContains(expectedSubstring, substring = true)
    }

    @Test fun unobservedPendingRateLimitUnmatchedStoppedAndStaleStagesSurviveRestart() {
        // 1. Fresh install -> UNOBSERVED
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
            waitForStageTitle("هنوز فعال‌سازی ثبت نشده است")
        }

        // 2 & 3. Pending Hub proof + 429 rate limit across activity/process restart without hitting production network
        val now = System.currentTimeMillis()
        shell("svc wifi disable")
        shell("svc data disable")
        try {
            storage.savePendingBootstrap(
                JSONObject()
                    .put("phone", "09120000001")
                    .put("device_id", "emu-phase25-device")
                    .put("nonce", "n".repeat(43))
                    .put("expires_at", now + 600_000L)
                    .put("sent", true)
                    .toString()
            )
            DriverActivationStageStore(context).updateTrace {
                it.copy(lastStage = DriverActivationStage.PENDING_HUB_PROOF, firstAttemptAtMs = now - 2_000L)
            }
            resetRuntimeInstance()
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
                waitForStageTitle("در انتظار تأیید پیامک توسط هاب")
            }

            // 3. 429 rate limit across restart without replacing challenge
            storage.savePendingBootstrap(
                JSONObject()
                    .put("phone", "09120000001")
                    .put("device_id", "emu-phase25-device")
                    .put("nonce", "n".repeat(43))
                    .put("expires_at", now + 600_000L)
                    .put("sent", true)
                    .put("throttled_until", now + 60_000L)
                    .toString()
            )
            resetRuntimeInstance()
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
                waitForStageTitle("محدودیت موقت سرور")
            }
        } finally {
            shell("svc wifi enable")
            shell("svc data enable")
        }

        // 4. Unmatched registration across restart
        storage.savePendingBootstrap(null)
        DriverActivationStageStore(context).updateTrace {
            it.copy(
                lastStage = DriverActivationStage.UNMATCHED_REGISTRATION,
                lastFailureCategory = "unmatched_registration",
                lastMessage = "شماره یا نام در ناوگان تأیید نشد."
            )
        }
        resetRuntimeInstance()
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
            waitForStageTitle("شماره یا نام با ناوگان مطابقت ندارد")
        }

        // 5. Explicit stop across restart
        runBlocking { DriverActivationRuntime.get(context).reset() }
        resetRuntimeInstance()
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
            waitForStageTitle("فعال‌سازی به درخواست کاربر متوقف شد")
        }

        // 6. Stale heartbeat on enrolled driver across restart (offline so no production health ping fires)
        shell("svc wifi disable")
        shell("svc data disable")
        try {
            runBlocking {
                val staleAt = System.currentTimeMillis() - 1_500_000L
                repository.saveConfig(
                    ForwardConfig(
                        driverPhone = "09120000001",
                        driverFullName = "راننده آزمایشی",
                        setupCompleted = true,
                        isMasterEnabled = true,
                        userConsentGiven = true,
                        endpointUrl = "https://192.0.2.1/api/v1/otp/sms-forwarder/09120000001",
                        authHeaderValue = "a".repeat(64),
                        forwarderSecret = "a".repeat(64)
                    )
                )
                DriverActivationStageStore(context).updateTrace {
                    it.copy(
                        lastStage = DriverActivationStage.READY,
                        firstHealthReceiptAtMs = staleAt,
                        lastHealthObservedAtMs = staleAt
                    )
                }
            }
            resetRuntimeInstance()
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
                compose.waitUntil(10_000L) {
                    runCatching {
                        compose.onNodeWithTag("activation_stage_badge").assertTextContains("سلامت قدیمی / قطع")
                    }.isSuccess
                }
                compose.onNodeWithTag("activation_stage_title").assertTextContains("سلامت", substring = true)
            }
        } finally {
            shell("svc wifi enable")
            shell("svc data enable")
        }
    }

    @Test fun grantWithoutHealthPromotesToReadyOnFirstAuthenticatedReceiptAndMeasuresTimings() {
        val healthCalls = AtomicInteger(0)
        val allowHealthReply = java.util.concurrent.CountDownLatch(1)
        val server = ServerSocket(0).apply { soTimeout = 10_000 }
        val serverThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val accepted = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        accepted.use { socket ->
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
                            allowHealthReply.await(3, java.util.concurrent.TimeUnit.SECONDS)
                            healthCalls.incrementAndGet()
                            val resp = """{"success":true,"status":"ready","protocol":"barpro-otp-v1"}"""
                            socket.getOutputStream().apply {
                                write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${resp.length}\r\nConnection: close\r\n\r\n$resp").toByteArray())
                                flush()
                            }
                        }
                    }
                }
            }
        }

        try {
            val tAttempt = System.currentTimeMillis()
            val creds = EnrollmentCredentials(
                driverPhone = "09120000001",
                endpointUrl = "http://127.0.0.1:${server.localPort}/api/v1/otp/sms-forwarder/09120000001",
                webhookToken = "a".repeat(64),
                hubMci = "09120000002",
                hubIrancell = "09350000003",
                driverName = "راننده آزمایشی"
            )
            runBlocking {
                repository.saveConfig(
                    creds.applyTo(ForwardConfig(), "emu-phase25-device").copy(allowCleartextTransport = true)
                )
            }
            val tGrant = System.currentTimeMillis()
            DriverActivationStageStore(context).updateTrace {
                it.copy(
                    lastStage = DriverActivationStage.GRANT_WITHOUT_HEALTH,
                    firstAttemptAtMs = tAttempt,
                    grantAppliedAtMs = tGrant
                )
            }

            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                compose.waitUntil(15_000L) {
                    runCatching {
                        compose.onNodeWithTag("activation_stage_badge").assertTextContains("در انتظار تأیید سلامت")
                    }.isSuccess
                }
                val tHandoffStart = System.currentTimeMillis()
                allowHealthReply.countDown()
                DriverActivationRuntime.get(context).markHealthCheckHandoffIfPending(tHandoffStart)
                val healthResult = runBlocking { repository.performAuthenticatedDriverHealthCheck(context) }
                val tReceipt = System.currentTimeMillis()
                assertEquals(ServerHealthStatus.CONNECTED, healthResult.status)
                assertTrue(healthCalls.get() >= 1)

                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[MainViewModel::class.java].refreshActivationStage()
                }

                compose.waitUntil(10_000L) {
                    runCatching {
                        compose.onNodeWithTag("activation_stage_badge").assertTextContains("فعال و آماده")
                    }.isSuccess
                }
                val tVisible = System.currentTimeMillis()
                compose.onNodeWithTag("activation_stage_timings").performScrollTo().assertExists()

                val grantToHandoffMs = tHandoffStart - tGrant
                val handoffToReceiptMs = tReceipt - tHandoffStart
                val receiptToVisibleMs = tVisible - tReceipt
                Log.i(
                    "Phase25E2E",
                    "timings grant_to_handoff_ms=$grantToHandoffMs handoff_to_receipt_ms=$handoffToReceiptMs receipt_to_visible_ms=$receiptToVisibleMs"
                )
                assertTrue(handoffToReceiptMs >= 0L && receiptToVisibleMs >= 0L)
            }
        } finally {
            server.close()
            serverThread.join(1000)
        }
    }
}
