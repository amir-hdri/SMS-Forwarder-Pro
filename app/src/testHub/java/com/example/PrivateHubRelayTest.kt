package com.example

import android.Manifest
import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import com.example.data.local.AppDatabase
import com.example.crypto.AesEncryptionUtils
import com.example.crypto.SecureStorageManager
import com.example.data.model.ForwardConfig
import com.example.data.model.ForwardLog
import com.example.data.model.ForwardStatus
import com.example.data.repository.SmsForwardRepository
import com.example.enrollment.DeviceBootstrapKey
import com.example.network.SmsForwarderClient
import com.example.utils.SmsFallbackEnvelope
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class PrivateHubRelayTest {
    @get:Rule val secureStorage = SecureStorageTestRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var manager: WorkManagerImpl

    @Before fun prepare() {
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS)
        val queued = LinkedBlockingQueue<Runnable>()
        WorkManager.initialize(context, Configuration.Builder().setExecutor(Executor { queued.add(it) })
            .setTaskExecutor(Executor { queued.add(it) }).build())
        manager = WorkManager.getInstance(context) as WorkManagerImpl
    }
    @After fun close() { manager.workDatabase.close(); WorkManagerImpl.setDelegate(null) }

    @Test fun scopedHubRelaysDriverHmacThroughEncryptedOutboxToAuthoritativeTlsGateway() = runBlocking {
        OwnedHubTlsServer().use { owned ->
            val count = AtomicInteger()
            val shared = "synthetic-server-only-global-secret"
            val phone = "09120000001"
            val scopedToken = "HUB1_" + "a".repeat(16) + "_" + "b".repeat(64)
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            owned.server.createContext("/api/v1/otp/sms-gateway") { exchange ->
                val rawBody = exchange.requestBody.readBytes()
                val json = JSONObject(rawBody.toString(Charsets.UTF_8))
                require(exchange.requestHeaders.getFirst("X-OTP-Webhook-Token") == scopedToken)
                val hash = MessageDigest.getInstance("SHA-256").digest(rawBody).joinToString("") { "%02x".format(it) }
                val device = exchange.requestHeaders.getFirst("X-OTP-Hub-Device")
                val timestamp = exchange.requestHeaders.getFirst("X-OTP-Hub-Timestamp")
                val nonce = exchange.requestHeaders.getFirst("X-OTP-Hub-Nonce")
                val proof = "barpro-hub-request-v1\n$device\nPOST\n/api/v1/otp/sms-gateway\n$timestamp\n$nonce\n$hash"
                require(java.security.Signature.getInstance("SHA256withRSA").run {
                    initVerify(pair.public); update(proof.toByteArray(Charsets.UTF_8))
                    verify(android.util.Base64.decode(exchange.requestHeaders.getFirst("X-OTP-Hub-Signature"), android.util.Base64.NO_WRAP))
                })
                val text = json.getString("text")
                val derived = Mac.getInstance("HmacSHA256").run {
                    init(SecretKeySpec(shared.toByteArray(), "HmacSHA256")); doFinal("barpro-driver-v1:$phone".toByteArray())
                }.joinToString("") { "%02x".format(it) }
                val expected = Mac.getInstance("HmacSHA256").run {
                    init(SecretKeySpec(derived.toByteArray(), "HmacSHA256")); doFinal(text.substringBeforeLast('#').toByteArray())
                }.take(16).joinToString("") { "%02x".format(it) }
                val accepted = MessageDigest.isEqual(expected.toByteArray(), text.substringAfterLast('#').toByteArray())
                count.incrementAndGet()
                val body = if (accepted) "{\"success\":true,\"status\":\"success\",\"otp_detected\":true}" else "{}"
                exchange.sendResponseHeaders(if (accepted) 200 else 403, body.length.toLong())
                exchange.responseBody.use { it.write(body.toByteArray()) }
            }
            val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            try {
                val repository = SmsForwardRepository(db, SmsForwarderClient(owned.client, DeviceBootstrapKey { pair }), context)
                repository.saveConfig(ForwardConfig(endpointUrl = owned.root + "/api/v1/otp/sms-forwarder",
                    authHeaderValue = scopedToken, forwarderSecret = scopedToken,
                    isMasterEnabled = true, userConsentGiven = true, setupCompleted = true, maxRetries = 0))
                val driverSecret = SmsFallbackEnvelope.deriveDriverKey(shared, phone)
                val envelope = SmsFallbackEnvelope.encode(phone, System.currentTimeMillis().coerceAtLeast(1), "54321", driverSecret)
                val success = repository.processIncomingSms(phone, envelope)
                assertEquals("A device-scoped Hub does not possess the Driver HMAC key; the server verifies it", ForwardStatus.SUCCESS, success.status)
                assertEquals(200, success.httpStatusCode)
                assertEquals(phone, success.recipientPhone)
                assertTrue(success.encryptedBody!!.startsWith("v2:"))
                val unknownCarrierOrigin = repository.processIncomingSms("Unknown", envelope)
                assertEquals(ForwardStatus.SKIPPED, unknownCarrierOrigin.status)
                assertEquals(ForwardStatus.SKIPPED, repository.processIncomingSms("Dispatch $phone", envelope).status)
                assertEquals(1, count.get())
                val retryWithNewHubArrival = repository.processIncomingSms(phone, envelope, System.currentTimeMillis() + 1500L)
                assertEquals(success.id, retryWithNewHubArrival.id)
                val forged = envelope.substringBeforeLast('#') + "#" + "0".repeat(32)
                val rejection = repository.processIncomingSms(phone, forged)
                assertEquals(ForwardStatus.SKIPPED, rejection.status)
                assertEquals("The authoritative rejection must come from the server", 403, rejection.httpStatusCode)
                assertEquals(2, count.get())
            } finally { db.close() }
        }
    }

    @Test fun recoversThousandQueuedDriversWithoutTruncatingOrMixingEvents() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val confirmed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val stamp = System.currentTimeMillis()
            val token = "a".repeat(64)
            val client = SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                val parsed = requireNotNull(SmsFallbackEnvelope.parse(body.getString("text")))
                val accepted = request.url.encodedPath == "/api/v1/otp/sms-gateway" &&
                    parsed.phone == body.getString("from") && parsed.timestamp == stamp && confirmed.add(parsed.phone)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(if (accepted) 200 else 409).message("Local queue fixture")
                    .body((if (accepted) """{"success":true,"status":"success","otp_detected":true}""" else "{}").toResponseBody())
                    .build()
            }.build())
            val repository = SmsForwardRepository(db, client, context)
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                endpointUrl = "https://fleet.example.test/api/v1/otp/sms-forwarder", authHeaderValue = token, maxRetries = 0))
            val key = SecureStorageManager.getInstance(context).getOrCreateOutboxKey()
            val phones = (0 until 1000).map { "09129" + it.toString().padStart(6, '0') }.toSet()
            for (phone in phones) {
                val frame = SmsFallbackEnvelope.encode(phone, stamp, "54321", token)
                val sealed = AesEncryptionUtils.encrypt(frame, key)
                db.forwardLogDao().insertLog(ForwardLog(sender = phone, messageBody = "[synthetic relay]",
                    recipientPhone = phone, receivedTimestamp = stamp, encryptedBody = "v2:${sealed.iv}:${sealed.ciphertext}"))
            }

            val started = System.nanoTime()
            assertEquals(1000, repository.syncOfflinePendingLogs())
            assertEquals(phones, confirmed)
            assertEquals(0, repository.syncOfflinePendingLogs())
            println("HUB OUTBOX: 1000 distinct rows recovered in ${(System.nanoTime() - started) / 1_000_000}ms")
        } finally { db.close() }
    }

    @Test fun anArrivalStampedLegacyRelayStillDeduplicatesTheExactPacket() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val posts = AtomicInteger()
            val repository = SmsForwardRepository(db, SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
                posts.incrementAndGet()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"success":true,"status":"success","otp_detected":true}""".toResponseBody()).build()
            }.build()), context)
            val token = "a".repeat(64)
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                endpointUrl = "https://fleet.example.test/api/v1/otp/sms-forwarder", authHeaderValue = token, maxRetries = 0))
            val now = System.currentTimeMillis()
            val phone = "09120000001"
            val frame = SmsFallbackEnvelope.encode(phone, now - 5_000, "54321", SmsFallbackEnvelope.deriveDriverKey(token, phone))
            val original = repository.processIncomingSms(phone, frame, now)
            assertEquals(ForwardStatus.SUCCESS, original.status)
            db.forwardLogDao().updateLog(original.copy(receivedTimestamp = now)) // v10 stored Hub arrival time.

            val replay = repository.processIncomingSms(phone, frame, now + 1_000)

            assertEquals(original.id, replay.id)
            assertEquals(1, posts.get())
        } finally { db.close() }
    }

    @Test fun anExpiringRowCannotAbortRecoveryForFreshRows() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val now = System.currentTimeMillis()
            val expiringSender = "09120000001"
            val posted = AtomicInteger()
            val repository = SmsForwardRepository(db, SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val payload = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                val expiring = payload.getString("from") == expiringSender
                if (expiring) com.example.network.ServerClock.observeHttpDate(context, now + 40_000, systemNowMs = now)
                else posted.incrementAndGet()
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (expiring) 503 else 200).message("Fixture")
                    .body((if (expiring) "{}" else """{"success":true,"status":"success","otp_detected":true}""").toResponseBody()).build()
            }.build()), context)
            val token = "a".repeat(64)
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                endpointUrl = "https://fleet.example.test/api/v1/otp/sms-forwarder", authHeaderValue = token, maxRetries = 1))
            val key = SecureStorageManager.getInstance(context).getOrCreateOutboxKey()
            val phones = listOf(expiringSender) + (10..18).map { "091200000$it" }
            for (phone in phones) {
                val stamp = if (phone == expiringSender) now - 280_000 else now
                val sealed = AesEncryptionUtils.encrypt(SmsFallbackEnvelope.encode(phone, stamp, "54321", token), key)
                db.forwardLogDao().insertLog(ForwardLog(sender = phone, messageBody = "[synthetic relay]",
                    recipientPhone = phone, receivedTimestamp = stamp, encryptedBody = "v2:${sealed.iv}:${sealed.ciphertext}"))
            }

            assertEquals(9, repository.syncOfflinePendingLogs())
            assertEquals(9, posted.get())
            assertEquals(ForwardStatus.SKIPPED, db.forwardLogDao().getLogById(1)?.status)
        } finally {
            com.example.network.ServerClock.resetForTest(context)
            db.close()
        }
    }
}
