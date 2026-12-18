package com.example

import android.app.Application
import com.example.enrollment.*
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BootstrapCoordinatorTest {
    @Test fun processRestartPollsSameChallengeWithoutSendingSecondSms() = runBlocking {
        var staged: String? = null
        var requests = 0
        var sends = 0
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        fun coordinator() = BootstrapCoordinator("https://fleet.example.test".toHttpUrl(), DeviceBootstrapKey { pair },
            challenge = { phone, device, _ ->
                assertEquals("09120000001", phone); assertEquals("synthetic-device", device)
                requests++
                JSONObject().put("protocol", "barpro-bootstrap-v1").put("nonce", "n".repeat(43)).put("expires_in", 900)
                    .put("hub_phone_mci", "09120000002").put("hub_phone_irancell", "09350000003")
            }, poll = { _, _, _ -> throw java.io.IOException("synthetic response loss") },
            stage = { staged = it }, loadStage = { staged }, permissionsGranted = { true },
            sendSms = { number, nonce, _ -> assertEquals("09120000002", number); assertEquals("n".repeat(43), nonce); sends++; true },
            pause = {})
        repeat(2) {
            try { coordinator().start("09120000001", "synthetic-device"); fail("Network failure expected") }
            catch (_: java.io.IOException) { }
        }
        assertEquals(1, requests)
        assertEquals(1, sends)
        assertTrue(JSONObject(staged!!).getBoolean("sent"))
    }

    @Test fun permissionsGatePersistsIntentWithoutSendingOrCreatingChallenge() = runBlocking {
        var staged: String? = null
        val coordinator = BootstrapCoordinator("https://fleet.example.test".toHttpUrl(), DeviceBootstrapKey(),
            challenge = { _, _, _ -> error("Permission gate must precede HTTP") }, poll = { _, _, _ -> error("No polling") },
            stage = { staged = it }, loadStage = { staged }, permissionsGranted = { false },
            sendSms = { _, _, _ -> error("No SMS without permission") })
        try { coordinator.start("09120000001", "synthetic-device"); fail("Permissions required") }
        catch (_: BootstrapNeedsPermissions) { }
        assertEquals("09120000001", JSONObject(staged!!).getString("phone"))
    }

    @Test fun pollRecoversFromTransientEofWithoutAbortingOrResendingSms() = runBlocking {
        var staged: String? = null
        var sends = 0
        var pollCalls = 0
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val coordinator = BootstrapCoordinator("https://fleet.example.test".toHttpUrl(), DeviceBootstrapKey { pair },
            challenge = { _, _, _ ->
                JSONObject().put("protocol", "barpro-bootstrap-v1").put("nonce", "n".repeat(43)).put("expires_in", 900)
                    .put("hub_phone_mci", "09120000002").put("hub_phone_irancell", "09350000003")
            },
            poll = { _, _, _ ->
                pollCalls++
                if (pollCalls <= 2) throw java.io.EOFException("unexpected end of stream on https://fleet.example.test/...")
                JSONObject().put("status", "pending")
            },
            stage = { staged = it }, loadStage = { staged }, permissionsGranted = { true },
            sendSms = { _, _, _ -> sends++; true }, pause = {})
        try {
            coordinator.start("09120000001", "synthetic-device")
            fail("Expected BootstrapPending after 60 pending polls")
        } catch (_: BootstrapPending) { }
        assertEquals(1, sends)
        assertEquals(60, pollCalls)
    }

    @Test fun bootstrapClientPollRetriesAfterPrematureStreamEndOnRealSocket() = runBlocking {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val key = DeviceBootstrapKey { pair }
        val connections = java.util.concurrent.atomic.AtomicInteger(0)
        val headersSeen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = java.net.ServerSocket(0).apply { soTimeout = 4000 }
        val serverThread = kotlin.concurrent.thread(isDaemon = true) {
            repeat(3) {
                runCatching {
                    server.accept().use { socket ->
                        val count = connections.incrementAndGet()
                        val input = socket.getInputStream()
                        val buf = StringBuilder()
                        while (!buf.endsWith("\r\n\r\n")) {
                            val b = input.read(); if (b < 0) return@use
                            buf.append(b.toChar())
                        }
                        val headerBlock = buf.toString()
                        headersSeen.add(headerBlock)
                        val len = Regex("(?im)^Content-Length: (\\d+)").find(headerBlock)?.groupValues?.get(1)?.toInt() ?: 0
                        repeat(len) { input.read() }
                        if (count == 2) {
                            // First poll connection drops before response headers (unexpected end of stream).
                            return@use
                        }
                        val json = if (count == 1) {
                            """{"protocol":"barpro-bootstrap-v1","nonce":"${"n".repeat(43)}","expires_in":900,"hub_phone_mci":"09120000002","hub_phone_irancell":""}"""
                        } else {
                            """{"status":"pending"}"""
                        }
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.length}\r\nConnection: close\r\n\r\n$json").toByteArray())
                            flush()
                        }
                    }
                }
            }
        }
        try {
            val client = BootstrapClient("http://127.0.0.1:${server.localPort}/".toHttpUrl(), okhttp3.OkHttpClient(), key)
            val challenge = client.challenge("09120000001", "synthetic-device", key.publicKey())
            assertEquals("n".repeat(43), challenge.getString("nonce"))
            assertTrue(headersSeen[0].contains("Connection: close", ignoreCase = true))
            val poll = client.poll("n".repeat(43), "synthetic-device", key.signature("n".repeat(43), "synthetic-device"))
            assertEquals("pending", poll.getString("status"))
            assertEquals(3, connections.get())
        } finally {
            server.close()
            serverThread.join(1000)
        }
    }

    @Test fun expiredChallengePreservesRequestedNameAcrossRenewal() = runBlocking {
        var staged: String? = JSONObject()
            .put("phone", "09120000001")
            .put("device_id", "synthetic-device")
            .put("requested_name", "علی رضایی")
            .put("nonce", "a".repeat(43))
            .put("expires_at", 100L)
            .toString()
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val coordinator = BootstrapCoordinator("https://fleet.example.test".toHttpUrl(), DeviceBootstrapKey { pair },
            challenge = { _, _, _ ->
                JSONObject().put("protocol", "barpro-bootstrap-v1").put("nonce", "b".repeat(43)).put("expires_in", 900)
                    .put("hub_phone_mci", "09120000002").put("hub_phone_irancell", "")
            },
            poll = { _, _, _ -> JSONObject().put("status", "pending") },
            stage = { staged = it }, loadStage = { staged }, permissionsGranted = { true },
            sendSms = { _, _, _ -> true }, now = { 200L }, pause = {})
        try {
            coordinator.start("09120000001", "synthetic-device")
            fail("Expected BootstrapPending")
        } catch (_: BootstrapPending) { }
        val updated = JSONObject(staged!!)
        assertEquals("b".repeat(43), updated.getString("nonce"))
        assertEquals("علی رضایی", updated.getString("requested_name"))
    }

    @Test fun throttledPollPersistsWindowAndResumesSameChallengeWithoutResendingSms() = runBlocking {
        var staged: String? = null
        var requests = 0
        var sends = 0
        var polls = 0
        var clock = 1_000L
        val events = mutableListOf<BootstrapEvent>()
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        fun coordinator() = BootstrapCoordinator(
            "https://fleet.example.test".toHttpUrl(),
            DeviceBootstrapKey { pair },
            challenge = { _, _, _ ->
                requests++
                JSONObject().put("protocol", "barpro-bootstrap-v1").put("nonce", "n".repeat(43))
                    .put("expires_in", 900).put("hub_phone_mci", "09120000002").put("hub_phone_irancell", "")
            },
            poll = { _, _, _ ->
                polls++
                if (polls == 1) throw BootstrapHttpException(429, "poll")
                JSONObject().put("status", "pending")
            },
            stage = { staged = it },
            loadStage = { staged },
            permissionsGranted = { true },
            sendSms = { _, _, _ -> sends++; true },
            now = { clock },
            pause = { clock += 1_000L },
            throttlePause = {
                // Simulate app restart / stop during throttle wait, then advancing clock past window.
                clock += BootstrapCoordinator.THROTTLE_RETRY_MS
            },
            onEvent = { events.add(it) }
        )
        try {
            coordinator().start("09120000001", "synthetic-device")
            fail("Expected BootstrapPending")
        } catch (_: BootstrapPending) { }
        assertEquals(1, requests)
        assertEquals(1, sends)
        assertTrue(events.any { it is BootstrapEvent.Throttled })
        assertTrue(JSONObject(staged!!).getLong("throttled_until") > 1_000L)
    }

    @Test fun restartWhileThrottledWaitsBeforePollingAndNeverResendsSms() = runBlocking {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        var clock = 10_000L
        var staged: String? = JSONObject()
            .put("phone", "09120000001")
            .put("device_id", "synthetic-device")
            .put("nonce", "n".repeat(43))
            .put("expires_at", 900_000L)
            .put("destination", "09120000002")
            .put("public_key", DeviceBootstrapKey { pair }.publicKey())
            .put("server", "https://fleet.example.test/")
            .put("sent", true)
            .put("protocol", "barpro-bootstrap-v1")
            .put("throttled_until", 50_000L)
            .toString()
        var sends = 0
        var pollsBeforeExpiry = 0
        val coordinator = BootstrapCoordinator(
            "https://fleet.example.test".toHttpUrl(),
            DeviceBootstrapKey { pair },
            challenge = { _, _, _ -> error("Existing challenge must be reused") },
            poll = { _, _, _ ->
                if (clock < 50_000L) pollsBeforeExpiry++
                JSONObject().put("status", "pending")
            },
            stage = { staged = it },
            loadStage = { staged },
            permissionsGranted = { true },
            sendSms = { _, _, _ -> sends++; true },
            now = { clock },
            pause = { clock += 5_000L },
            throttlePause = { clock = 50_000L }
        )
        try {
            coordinator.start("09120000001", "synthetic-device")
            fail("Expected BootstrapPending")
        } catch (_: BootstrapPending) { }
        assertEquals(0, sends)
        assertEquals(0, pollsBeforeExpiry)
    }

    @Test fun challengeRateLimitWaitsWithoutHammeringChallengeEndpoint() = runBlocking {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        var clock = 10_000L
        var staged: String? = null
        var challengeCalls = 0
        val events = mutableListOf<BootstrapEvent>()
        val coordinator = BootstrapCoordinator(
            "https://fleet.example.test".toHttpUrl(),
            DeviceBootstrapKey { pair },
            challenge = { _, _, _ ->
                challengeCalls++
                throw BootstrapHttpException(429, "rate_limited")
            },
            poll = { _, _, _ -> error("No nonce yet") },
            stage = { staged = it },
            loadStage = { staged },
            permissionsGranted = { true },
            sendSms = { _, _, _ -> true },
            now = { clock },
            throttlePause = { /* Do not advance clock past throttle window on immediate retry */ },
            onEvent = { events.add(it) }
        )
        try {
            coordinator.start("09120000001", "synthetic-device")
            fail("Expected 429")
        } catch (error: BootstrapHttpException) {
            assertEquals(429, error.code)
        }
        assertEquals(1, challengeCalls)
        try {
            coordinator.start("09120000001", "synthetic-device")
            fail("Expected BootstrapPending while pre-challenge throttle active")
        } catch (_: BootstrapPending) { }
        assertEquals(1, challengeCalls)
        assertTrue(events.count { it is BootstrapEvent.Throttled } >= 2)
    }

    @Test fun challengeRateLimitHonorsServerRetryAfterSeconds() = runBlocking {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        var staged: String? = null
        val coordinator = BootstrapCoordinator(
            "https://fleet.example.test".toHttpUrl(),
            DeviceBootstrapKey { pair },
            challenge = { _, _, _ -> throw BootstrapHttpException(429, "challenge", retryAfterSeconds = 7) },
            poll = { _, _, _ -> error("No nonce yet") },
            stage = { staged = it },
            loadStage = { staged },
            permissionsGranted = { true },
            sendSms = { _, _, _ -> true },
            now = { 10_000L },
            throttlePause = {}
        )
        try {
            coordinator.start("09120000001", "synthetic-device")
            fail("Expected 429")
        } catch (error: BootstrapHttpException) {
            assertEquals(429, error.code)
        }
        assertEquals(17_000L, JSONObject(staged!!).getLong("throttled_until"))
    }

    @Test fun pollRateLimitHonorsServerRetryAfterSeconds() = runBlocking {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        var staged: String? = null
        var polls = 0
        val events = mutableListOf<BootstrapEvent>()
        val coordinator = BootstrapCoordinator(
            "https://fleet.example.test".toHttpUrl(),
            DeviceBootstrapKey { pair },
            challenge = { _, _, _ ->
                JSONObject().put("protocol", "barpro-bootstrap-v1").put("nonce", "n".repeat(43)).put("expires_in", 900)
                    .put("hub_phone_mci", "09120000002").put("hub_phone_irancell", "09350000003")
            },
            poll = { _, _, _ ->
                polls++
                if (polls == 1) throw BootstrapHttpException(429, "poll", retryAfterSeconds = 42)
                JSONObject().put("status", "pending")
            },
            stage = { staged = it },
            loadStage = { staged },
            permissionsGranted = { true },
            sendSms = { _, _, _ -> true },
            now = { 100_000L },
            pause = {},
            throttlePause = {},
            onEvent = { events.add(it) }
        )
        try {
            coordinator.start("09120000001", "synthetic-device")
            fail("Expected BootstrapPending while throttled")
        } catch (_: BootstrapPending) {
        }
        val throttled = events.filterIsInstance<BootstrapEvent.Throttled>()
        assertTrue(throttled.isNotEmpty())
        assertEquals(142_000L, throttled.first().untilMs)
    }

    @Test fun simOriginMismatchRotatesToNextSimImmediatelyWithSameDestination() = runBlocking {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        var staged: String? = null
        var dispatchAttempts = 0
        var forcedSends = 0
        val destinationsSent = mutableListOf<String>()
        val coordinator = BootstrapCoordinator(
            "https://fleet.example.test".toHttpUrl(),
            DeviceBootstrapKey { pair },
            challenge = { _, _, _ ->
                JSONObject().put("protocol", "barpro-bootstrap-v1").put("nonce", "n".repeat(43)).put("expires_in", 900)
                    .put("hub_phone_mci", "09120000002").put("hub_phone_irancell", "09350000003")
            },
            poll = { _, _, _ -> throw BootstrapHttpException(403, "poll", reason = "sim_origin_mismatch") },
            stage = { staged = it },
            loadStage = { staged },
            permissionsGranted = { true },
            sendSms = { destination, _, _ -> dispatchAttempts++; destinationsSent.add(destination); true },
            forceSendSms = { destination, _, _ -> forcedSends++; dispatchAttempts++; destinationsSent.add(destination); true },
            now = { 1_000_000L },
            pause = {},
            throttlePause = {},
            smsState = { nonce ->
                if (dispatchAttempts == 0) null
                else BootstrapSmsDispatch.State(
                    nonce = nonce,
                    attemptAt = 970_000L,
                    attempts = dispatchAttempts,
                    status = "sent",
                    retryAt = 1_090_000L,
                    message = null,
                    subscriptionCount = 2
                )
            }
        )
        try {
            coordinator.start("09120000001", "synthetic-device")
            fail("Expected terminal 403 after rotations are exhausted")
        } catch (error: BootstrapHttpException) {
            assertEquals(403, error.code)
            assertEquals("sim_origin_mismatch", error.reason)
        }
        assertEquals(4, forcedSends)
        // Destination must not rotate in lockstep with the SIM: with two candidate
        // SIMs the hub destination changes only after both SIMs were tried.
        assertEquals(
            listOf("09120000002", "09120000002", "09350000003", "09350000003", "09120000002"),
            destinationsSent
        )
    }

    @Test fun poll403RegistrationDenialSurfacesExactReasonWithoutRotation() = runBlocking {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        var staged: String? = null
        var sends = 0
        var forcedSends = 0
        val coordinator = BootstrapCoordinator(
            "https://fleet.example.test".toHttpUrl(),
            DeviceBootstrapKey { pair },
            challenge = { _, _, _ ->
                JSONObject().put("protocol", "barpro-bootstrap-v1").put("nonce", "n".repeat(43)).put("expires_in", 900)
                    .put("hub_phone_mci", "09120000002").put("hub_phone_irancell", "09350000003")
            },
            poll = { _, _, _ ->
                throw BootstrapHttpException(
                    403, "poll", reason = "no_active_registration", deniedAt = "1800000000"
                )
            },
            stage = { staged = it },
            loadStage = { staged },
            permissionsGranted = { true },
            sendSms = { _, _, _ -> sends++; true },
            forceSendSms = { _, _, _ -> forcedSends++; true },
            pause = {}
        )
        try {
            coordinator.start("09120000001", "synthetic-device")
            fail("Expected 403")
        } catch (error: BootstrapHttpException) {
            assertEquals(403, error.code)
            val message = error.message.orEmpty()
            assertEquals("no_active_registration", error.reason)
            assertEquals("1800000000", error.deniedAt)
            assertTrue(message, message.contains("ثبت"))
            val expectedTime = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(1_800_000_000_000L))
            assertTrue(message, message.contains(expectedTime))
        }
        assertEquals(1, sends)
        assertEquals(0, forcedSends)
    }
}
