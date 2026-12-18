package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.crypto.AesEncryptionUtils
import com.example.crypto.SecureStorageManager
import com.example.data.local.AppDatabase
import com.example.data.model.ForwardConfig
import com.example.data.model.ForwardLog
import com.example.data.repository.DriverSmsProbeResult
import com.example.data.repository.SmsForwardRepository
import com.example.network.SmsForwarderClient
import com.example.utils.SmsFallbackEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSmsManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class DriverSubscriptionRelayTest {
    @get:org.junit.Rule val secureStorage = SecureStorageTestRule()
    private fun manager(context: Application, id: Int? = null): SmsManager =
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val default = context.getSystemService(SmsManager::class.java)
            if (id == null) default else default.createForSubscriptionId(id)
        } else {
            @Suppress("DEPRECATION")
            if (id == null) SmsManager.getDefault() else SmsManager.getSmsManagerForSubscriptionId(id)
        }

    private fun probeClient(receipt: (Long) -> String = { "" }): SmsForwarderClient =
        SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            assertEquals("Only the test receipt may use HTTP in these GSM fixtures", "SMS_PROBE_STATUS", body.getString("event"))
            assertEquals("09120000001", body.getString("driver_phone"))
            val reply = receipt(body.getLong("probe_timestamp"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (reply.isEmpty()) 503 else 200).message("Probe status")
                .body(reply.toResponseBody("application/json".toMediaType())).build()
        }.build())

    @Before fun clearPreviousModemAndHealthObservations() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        context.getSharedPreferences("barpro_driver_subscription", Application.MODE_PRIVATE).edit().clear().commit()
        shadowOf(manager(context)).clearLastSentTextMessageParams()
        for (id in listOf(1, 17, 18)) shadowOf(manager(context, id)).clearLastSentTextMessageParams()
    }

    @Test @Config(sdk = [29, 34]) fun retryAndManualProbeKeepIncomingSubscriptionWithoutPhoneStateGrant() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        shadowOf(context).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(database, probeClient(), context)
        try {
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, allowCleartextTransport = true, isEncryptionEnabled = false, driverPhone = "09120000001", authHeaderValue = "a".repeat(64),
                endpointUrl = "http://87.107.160.251/api/v1/otp/sms-forwarder/09120000001",
                fallbackServerPhoneNumber = "09120000002", hubIrancellPhoneNumber = "09350000003"))
            val storage = SecureStorageManager.getInstance(context)
            val body = AesEncryptionUtils.encrypt("کد تایید: 543210", storage.getOrCreateOutboxKey())
            val id = database.forwardLogDao().insertLog(ForwardLog(sender = "20007777", messageBody = "***",
                recipientPhone = "09120000001", receivedTimestamp = System.currentTimeMillis(),
                encryptedBody = "v2:${body.iv}:${body.ciphertext}", simSlot = "SIM 2 (Sub #17)"))
            val result = repository.transmitPendingLog(id)
            assertTrue(result.errorMessage, result.isSuccess)
            @Suppress("DEPRECATION") val selected = shadowOf(manager(context, 17))
            assertNotNull("OTP must leave its original subscription", selected.lastSentTextMessageParams)
            selected.clearLastSentTextMessageParams()
            assertEquals(DriverSmsProbeResult.RECEIPT_UNCONFIRMED, repository.testDriverSmsRoute())
            assertEquals("The explicit probe must use the same subscription as OTP", "TEST",
                SmsFallbackEnvelope.parse(selected.lastSentTextMessageParams.text)?.code)
            @Suppress("DEPRECATION") val other = shadowOf(manager(context))
            assertNull("Neither packet may fall back to the other SIM", other.lastSentTextMessageParams)
        } finally { database.close() }
    }
    @Test fun manualProbeUsesOsSelectedSmsSimUntilAnOtpSubscriptionIsKnown() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        shadowOf(context).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(database, probeClient(), context)
        try {
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, allowCleartextTransport = true, isEncryptionEnabled = false,
                driverPhone = "09120000001", authHeaderValue = "a".repeat(64),
                endpointUrl = "http://87.107.160.251/api/v1/otp/sms-forwarder/09120000001",
                fallbackServerPhoneNumber = "09120000002", hubIrancellPhoneNumber = "09350000003"))
            assertEquals(DriverSmsProbeResult.RECEIPT_UNCONFIRMED, repository.testDriverSmsRoute())
            @Suppress("DEPRECATION") val selected = shadowOf(manager(context))
            assertNotNull("Probe must use the default SMS manager", selected.lastSentTextMessageParams)
            assertEquals("TEST", SmsFallbackEnvelope.parse(selected.lastSentTextMessageParams.text)?.code)
        } finally { database.close() }
    }

    @Test fun retryOfAnOlderOutboxCannotReplaceTheProbeSubscriptionLearnedFromNewerIntake() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        shadowOf(context).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(database, probeClient(), context)
        try {
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, allowCleartextTransport = true, isEncryptionEnabled = false,
                driverPhone = "09120000001", authHeaderValue = "a".repeat(64),
                endpointUrl = "http://87.107.160.251/api/v1/otp/sms-forwarder/09120000001",
                fallbackServerPhoneNumber = "09120000002", hubIrancellPhoneNumber = "09350000003"))
            com.example.utils.DriverSmsSubscription.remember(context, "09120000001", "SIM 2 (Sub #18)")
            val storage = SecureStorageManager.getInstance(context)
            val body = AesEncryptionUtils.encrypt("کد تایید: 543210", storage.getOrCreateOutboxKey())
            val id = database.forwardLogDao().insertLog(ForwardLog(sender = "20007777", messageBody = "***",
                recipientPhone = "09120000001", receivedTimestamp = System.currentTimeMillis(),
                encryptedBody = "v2:${body.iv}:${body.ciphertext}", simSlot = "SIM 2 (Sub #17)"))
            assertTrue(repository.transmitPendingLog(id).isSuccess)
            assertNotNull(shadowOf(manager(context, 17)).lastSentTextMessageParams)
            repository.testDriverSmsRoute()
            assertNotNull("Newer learned subscription must survive an older retry", shadowOf(manager(context, 18)).lastSentTextMessageParams)
        } finally { database.close() }
    }

    @Test fun notificationCaptureCannotConsumeTheAuthoritativeSmsSubscription() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        shadowOf(context).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        ShadowSmsManager.setDefaultSmsSubscriptionId(1)
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(database, SmsForwarderClient(OkHttpClient.Builder().addInterceptor {
            throw AssertionError("Driver must wait for GSM subscription metadata")
        }.build()), context)
        try {
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, allowCleartextTransport = true, isEncryptionEnabled = false,
                filterMode = com.example.data.model.ForwardFilterMode.ALL_MESSAGES,
                driverPhone = "09120000001", authHeaderValue = "a".repeat(64),
                endpointUrl = "http://87.107.160.251/api/v1/otp/sms-forwarder/09120000001",
                fallbackServerPhoneNumber = "09120000002", hubIrancellPhoneNumber = "09350000003"))
            val time = System.currentTimeMillis()
            val notification = repository.processIncomingSms("20007777", "کد تایید: 678901", time, "Notification Listener")
            assertEquals("Notification capture must wait for SMS_RECEIVED", com.example.data.model.ForwardStatus.SKIPPED, notification.status)
            assertNull(shadowOf(manager(context)).lastSentTextMessageParams)
            val authoritative = repository.processIncomingSms("20007777", "کد تایید: 678901", time, "SIM 2 (Sub #17)")
            assertEquals(com.example.data.model.ForwardStatus.SMS_DISPATCHED, authoritative.status)
            assertNotNull(shadowOf(manager(context, 17)).lastSentTextMessageParams)
        } finally { database.close() }
    }

    @Test fun concurrentFreshIntakeWinsOverRetrySeedingAnUnknownSubscription() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        shadowOf(context).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        val readUnknown = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val freshStarted = CountDownLatch(1)
        val freshFinished = CountDownLatch(1)
        val firstRead = AtomicBoolean(true)
        val preferences = context.getSharedPreferences("barpro_driver_subscription", Context.MODE_PRIVATE)
        val blockedPreferences = object : SharedPreferences by preferences {
            override fun getInt(key: String?, defaultValue: Int): Int {
                val value = preferences.getInt(key, defaultValue)
                if (firstRead.compareAndSet(true, false)) {
                    assertEquals("Start with an unknown subscription", -1, value)
                    readUnknown.countDown()
                    check(releaseRead.await(5, TimeUnit.SECONDS)) { "Retry read barrier timed out" }
                }
                return value
            }
        }
        val wrapped = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (name == "barpro_driver_subscription") blockedPreferences else super.getSharedPreferences(name, mode)
        }
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(database, probeClient(), wrapped)
        val executor = Executors.newFixedThreadPool(2)
        try {
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, allowCleartextTransport = true, isEncryptionEnabled = false,
                driverPhone = "09120000001", authHeaderValue = "a".repeat(64),
                endpointUrl = "http://87.107.160.251/api/v1/otp/sms-forwarder/09120000001",
                fallbackServerPhoneNumber = "09120000002", hubIrancellPhoneNumber = "09350000003"))
            val storage = SecureStorageManager.getInstance(context)
            val body = AesEncryptionUtils.encrypt("کد تایید: 543210", storage.getOrCreateOutboxKey())
            val id = database.forwardLogDao().insertLog(ForwardLog(sender = "20007777", messageBody = "***",
                recipientPhone = "09120000001", receivedTimestamp = System.currentTimeMillis(),
                encryptedBody = "v2:${body.iv}:${body.ciphertext}", simSlot = "SIM 2 (Sub #17)"))
            val retry = executor.submit<com.example.network.TransmissionResult> {
                runBlocking { repository.transmitPendingLog(id) }
            }
            assertTrue("Retry must reach its unknown-cache read", readUnknown.await(5, TimeUnit.SECONDS))
            val fresh = executor.submit {
                freshStarted.countDown()
                com.example.utils.DriverSmsSubscription.remember(context, "09120000001", "SIM 2 (Sub #18)")
                freshFinished.countDown()
            }
            assertTrue("Fresh intake writer must start", freshStarted.await(5, TimeUnit.SECONDS))
            // Unlocked code completes this write before retry resumes. Atomic seeding
            // instead serializes it after the seed, so the fresh observation wins.
            freshFinished.await(1, TimeUnit.SECONDS)
            releaseRead.countDown()
            assertTrue(retry.get(5, TimeUnit.SECONDS).isSuccess)
            fresh.get(5, TimeUnit.SECONDS)
            assertEquals("Fresh intake must survive the old retry seed", 18,
                com.example.utils.DriverSmsSubscription.known(context, "09120000001"))
            assertNotNull("Retry keeps its original subscription", shadowOf(manager(context, 17)).lastSentTextMessageParams)
            repository.testDriverSmsRoute()
            assertNotNull("Probe must use the fresh subscription", shadowOf(manager(context, 18)).lastSentTextMessageParams)
        } finally {
            releaseRead.countDown()
            executor.shutdownNow()
            check(executor.awaitTermination(5, TimeUnit.SECONDS))
            database.close()
        }
    }

    @Test fun manualProbeWaitsForTheMatchingReceiptWithoutResending() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        val modem = shadowOf(manager(context, 17))
        var firstSubmission: ShadowSmsManager.TextSmsParams? = null
        var lookups = 0
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(database, probeClient { timestamp ->
            val submission = modem.lastSentTextMessageParams
            assertEquals("One paid submission irrespective of receipt polling", firstSubmission ?: submission, submission)
            firstSubmission = submission
            val packet = requireNotNull(SmsFallbackEnvelope.parse(submission.text))
            assertEquals("TEST", packet.code)
            assertEquals(packet.timestamp, timestamp)
            val returnedTimestamp = if (++lookups == 1) timestamp - 1 else timestamp
            """{"success":true,"status":"probe_received","phone":"09120000001","probe_timestamp":$returnedTimestamp,"received_at":1800000000.25}"""
        }, context)
        try {
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, driverPhone = "09120000001", authHeaderValue = "a".repeat(64),
                fallbackServerPhoneNumber = "09120000002", hubIrancellPhoneNumber = "09350000003"))
            com.example.utils.DriverSmsSubscription.remember(context, "09120000001", "SIM 2 (Sub #17)")

            assertEquals(DriverSmsProbeResult.CONFIRMED, repository.testDriverSmsRoute())
            assertEquals("A receipt for another message cannot confirm the probe", 2, lookups)
            assertNull("The manual probe must not leave a retryable outbox item", database.forwardLogDao().getLatestLog())
        } finally { database.close() }
    }

    @Test fun cancellingProbeDuringSimLookupPreventsModemHandoff() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        val lookupStarted = CountDownLatch(1)
        val resumeLookup = CountDownLatch(1)
        val wrapped = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                if (name == "barpro_driver_subscription") {
                    lookupStarted.countDown()
                    check(resumeLookup.await(5, TimeUnit.SECONDS))
                }
                return super.getSharedPreferences(name, mode)
            }
        }
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(database, probeClient(), wrapped)
        try {
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, driverPhone = "09120000001", authHeaderValue = "a".repeat(64)))
            val probe = async(Dispatchers.Default) { repository.testDriverSmsRoute() }
            try {
                assertTrue("Probe must pass its initial checks and reach the SIM lookup", lookupStarted.await(5, TimeUnit.SECONDS))
                probe.cancel()
            } finally {
                resumeLookup.countDown()
                probe.join()
            }
            assertNull("STOP cancellation must be observed before entering the modem", shadowOf(manager(context)).lastSentTextMessageParams)
        } finally { database.close() }
    }

    @Test fun aNewProbeCannotSendWhileTheCurrentStopIsBeingSaved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = SmsForwardRepository(database, probeClient(), context)
        val identity = context.getSharedPreferences("barpro_device_identity", Context.MODE_PRIVATE)
        try {
            repository.saveConfig(ForwardConfig(isMasterEnabled = true, userConsentGiven = true,
                setupCompleted = true, driverPhone = "09120000001", authHeaderValue = "a".repeat(64)))
            identity.edit().putBoolean("driver_activation_stopped", true).commit()

            val result = repository.testDriverSmsRoute()

            assertNull("A STOP saved by the UI must already block a new probe", shadowOf(manager(context)).lastSentTextMessageParams)
            assertEquals(DriverSmsProbeResult.NOT_SENT, result)
        } finally {
            identity.edit().remove("driver_activation_stopped").commit()
            database.close()
        }
    }
}
