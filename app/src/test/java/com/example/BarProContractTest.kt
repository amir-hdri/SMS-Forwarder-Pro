package com.example

import android.app.Application
import com.example.data.model.ForwardConfig
import com.example.network.BarProContract
import com.example.network.SmsForwarderClient
import com.example.utils.SmsFallbackEnvelope
import com.example.utils.SmsParser
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BarProContractTest {
    private val config = ForwardConfig(
        endpointUrl = "https://barpro.test/api/v1/otp/sms-forwarder",
        authHeaderValue = "test-secret-32-bytes-for-forwarder", driverPhone = "+989120000001", maxRetries = 0
    )

    private fun client(body: String, code: Int = 200, requests: MutableList<Request> = mutableListOf()): SmsForwarderClient =
        SmsForwarderClient(OkHttpClient.Builder().addInterceptor { chain ->
            requests.add(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())

    @Test fun canonicalPayloadSeparatesRecipientFromGatewaySender() = runBlocking {
        val requests = mutableListOf<Request>()
        val result = client("""{"success":true,"status":"success","otp_detected":true}""", requests = requests)
            .forwardMessage("20007777", "کد تایید بارنامه: ۱۲۳۴۵۶", System.currentTimeMillis(), config)
        assertTrue(result.isSuccess)
        val request = requests.single()
        assertEquals(config.authHeaderValue, request.header(BarProContract.TOKEN_HEADER))
        assertEquals("09120000001", request.header(BarProContract.DRIVER_PHONE_HEADER))
        assertNull(request.header("X-Forwarder-Secret"))
        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val json = JSONObject(buffer.readUtf8())
        assertEquals("09120000001", json.getString("driver_phone"))
        assertEquals("20007777", json.getString("sender"))
        assertFalse(json.has("phone_number"))
        assertFalse(result.payloadSent.contains("۱۲۳۴۵۶"))
    }

    @Test fun duplicateStoredReceiptIsADeliveredOtpNotAFailure() = runBlocking {
        // A manual "استعلام" and every retry repost the stored SMS; the server answers
        // `duplicate` because it already holds that OTP. That is delivery, not an error.
        val result = client("""{"success":true,"status":"duplicate","otp_detected":true,"is_duplicate":true}""")
            .forwardMessage("20007777", "کد تایید بارنامه: 123456", System.currentTimeMillis(), config)
        assertTrue(result.isSuccess)
        assertEquals("123456", result.otpCode)
    }

    @Test fun pathBasedDriverPhoneEndpointIsAccepted() {
        val pathConfig = config.copy(endpointUrl = "https://barpro.test/api/v1/otp/sms-forwarder/09120000001")
        assertNull(BarProContract.configurationError(pathConfig))
        val webhookAliasConfig = config.copy(endpointUrl = "https://barpro.test/api/v1/otp/webhook/09120000001")
        assertNull(BarProContract.configurationError(webhookAliasConfig))
        val gatewayConfig = config.copy(endpointUrl = "https://barpro.test/api/v1/otp/sms-gateway", driverPhone = "")
        assertNull(BarProContract.configurationError(gatewayConfig, requireRecipient = false))
        assertTrue(BarProContract.isPathValid("/api/v1/otp/sms-gateway"))
        val invalidPhonePath = config.copy(endpointUrl = "https://barpro.test/api/v1/otp/sms-forwarder/12345")
        assertNotNull(BarProContract.configurationError(invalidPhonePath))
    }

    @Test fun timestampWindowMatchesServerWithoutAssumingDstOffsets() {
        val now = System.currentTimeMillis()
        assertTrue(BarProContract.isTimestampAcceptable(now - 299_999L, now))
        assertFalse(BarProContract.isTimestampAcceptable(now - 300_000L, now))
        assertTrue(BarProContract.isTimestampAcceptable(now + 30_000L, now))
        assertFalse(BarProContract.isTimestampAcceptable(now + 30_001L, now))
        assertFalse(BarProContract.isTimestampAcceptable(now - 3_605_000L, now))
        assertFalse(BarProContract.isTimestampAcceptable(now + 3_595_000L, now))
    }

    @Test fun ambiguousOtpErrorMessage() = runBlocking {
        val ambiguousResponse = """{"detail":"AMBIGUOUS_OTP: Multiple pending waybills awaiting OTP; driver_phone is required to disambiguate"}"""
        val result = client(ambiguousResponse, code = 422)
            .forwardMessage("20007777", "کد تایید: 123456", System.currentTimeMillis(), config)
        assertFalse(result.isSuccess)
        assertEquals(422, result.httpStatusCode)
        assertTrue(result.errorMessage?.contains("چندین بارنامه همزمان منتظر OTP هستند") == true)
    }

    @Test fun http200AloneIsNotAnOtpReceipt() = runBlocking {
        for (body in listOf("<html>login</html>", "{}", """{"status":"ignored"}""", """{"success":false}""")) {
            assertFalse(client(body).forwardMessage("UTCMS", "کد تایید: 123456", System.currentTimeMillis(), config).isSuccess)
        }
    }

    @Test fun healthProbeContainsNoSyntheticCodeOrRecipient() = runBlocking {
        val requests = mutableListOf<Request>()
        val result = client("""{"success":true,"status":"ready"}""", requests = requests).checkHealth(config)
        assertTrue(result.isSuccess)
        val buffer = Buffer()
        requests.single().body!!.writeTo(buffer)
        val bodyStr = buffer.readUtf8()
        assertTrue(bodyStr.contains("\"event\":\"HEALTH_CHECK\""))
        assertFalse(bodyStr.contains("\"code\""))
        assertFalse(bodyStr.contains("\"driver_phone\""))
        assertFalse(bodyStr.contains("\"phone\""))
        assertFalse(bodyStr.contains("\"otp\""))
        assertFalse(bodyStr.contains("\"text\""))
    }

    @Test fun staleSmsNeverReachesNetwork() = runBlocking {
        val requests = mutableListOf<Request>()
        val result = client("{}", requests = requests).forwardMessage("UTCMS", "کد تایید: 123456",
            System.currentTimeMillis() - 300_001, config)
        assertFalse(result.isSuccess)
        assertTrue(requests.isEmpty())
    }

    @Test fun rateLimitRetriesButAuthenticationAndExpiredCodesDoNot() {
        assertTrue(BarProContract.retryable(429))
        assertTrue(BarProContract.retryable(503))
        assertFalse(BarProContract.retryable(401))
        assertFalse(BarProContract.retryable(410))
    }

    @Test fun rejectUnsafeAndIncompleteConfiguration() {
        assertNotNull(BarProContract.configurationError(ForwardConfig()))
        assertNotNull(BarProContract.configurationError(config.copy(driverPhone = "")))
        assertNotNull(BarProContract.configurationError(config.copy(endpointUrl = "http://barpro.test/api/v1/otp/sms-forwarder")))
        assertNotNull(BarProContract.configurationError(config.copy(isEncryptionEnabled = true)))
        assertNull(BarProContract.configurationError(config))
    }

    @Test fun parsingDoesNotTruncatePhonesOrPreferTrackingNumbers() {
        for (text in listOf("کد تایید: 123456789", "کد ورود: 09123456789", "کد رهگیری بارنامه: 123456", "شماره بارنامه 12345 ثبت شد"))
            assertNull(text, SmsParser.extractOtp(text, sender = "7777000982"))
        assertEquals("12345", SmsParser.extractOtp("کد تایید: 12345", sender = "7777000982"))
        assertEquals("876543", SmsParser.extractOtp("کد رهگیری 123456 و کد تایید بارنامه: 876543", sender = "7777000982"))
        assertFalse(SmsParser.isUtcmsSms("300012345", "کد تایید اپلیکیشن خرید: 123456"))
    }

    @Test fun expandedOtpKeywordsMatchingBarProBackend() {
        assertEquals("849201", SmsParser.extractOtp("کد امنیتی: 849201", sender = "7777000982"))
        assertEquals("531246", SmsParser.extractOtp("کد صدور بارنامه 531246", sender = "20007777"))
        assertEquals("928310", SmsParser.extractOtp("رمز یکبارمصرف: 928310", sender = "30001923"))
        assertEquals("615249", SmsParser.extractOtp("کد مجوز ورود به بارپرو 615249", sender = "BARPRO"))
        assertEquals("739218", SmsParser.extractOtp("UTCMS auth code: 739218", sender = "UTCMS"))
        assertEquals("421093", SmsParser.extractOtp("کد ثبت سامانه بارنامه: 421093", sender = "10008545"))
        // Bare 6-digit numeric code inside coordinated message without keyword
        assertEquals("833282", SmsParser.extractOtp("پیام سامانه بارنامه 833282", sender = "7777000982"))
    }
    @Test fun probeReceiptRequiresExactPhoneTimestampAndPositiveReceiptTime() = runBlocking {
        val timestamp = System.currentTimeMillis()
        for ((body, expected) in listOf(
            """{"success":true,"status":"probe_received","phone":"09120000001","probe_timestamp":$timestamp,"received_at":1800000000.25}""" to true,
            """{"success":true,"status":"probe_received","phone":"09120000002","probe_timestamp":$timestamp,"received_at":1800000000.25}""" to false,
            """{"success":true,"status":"probe_received","phone":"09120000001","probe_timestamp":${timestamp - 1},"received_at":1800000000.25}""" to false,
            """{"success":true,"status":"probe_pending"}""" to false,
            """{"success":true,"status":"ready"}""" to false,
            """{"success":true,"status":"probe_received"}""" to false
        )) {
            val requests = mutableListOf<Request>()
            val result = client(body, requests = requests).checkSmsProbeReceipt(config, timestamp)
            assertEquals(body, expected, result.isSuccess)
            val request = requests.single()
            assertEquals("test-secret-32-bytes-for-forwarder", request.header(BarProContract.TOKEN_HEADER))
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            val payload = JSONObject(buffer.readUtf8())
            assertEquals("SMS_PROBE_STATUS", payload.getString("event"))
            assertEquals(timestamp, payload.getLong("probe_timestamp"))
            assertEquals("09120000001", payload.getString("driver_phone"))
            assertFalse(payload.has("text"))
        }
    }

    @Test fun centralSmsAndOtpReceiptsUsePlainHttp() = runBlocking {
        val requests = mutableListOf<Request>()
        val central = config.copy(endpointUrl = "https://87.107.160.251/api/v1/otp/sms-forwarder")
        client("""{"success":true,"status":"probe_pending"}""", requests = requests)
            .checkSmsProbeReceipt(central, System.currentTimeMillis())
        val otp = client("""{"success":true,"status":"otp_pending"}""", requests = requests)
        assertTrue(otp.checkOtpReceipt(central, "54321", System.currentTimeMillis(), otp.httpClient).isRetryable)

        assertEquals(2, requests.size)
        assertTrue(requests.all { it.url.toString() == "http://87.107.160.251/api/v1/otp/sms-forwarder" })
    }

    @Test fun centralOtpHealthAndGatewayDoNotUpgradeToHttps() = runBlocking {
        val requests = mutableListOf<Request>()
        val central = config.copy(endpointUrl = "https://87.107.160.251/api/v1/otp/sms-forwarder")
        val now = System.currentTimeMillis()
        val response = """{"success":true,"status":"success","otp_detected":true}"""
        assertTrue(client(response, requests = requests)
            .forwardMessage("20007777", "کد ورود: 54321", now, central).isSuccess)
        assertTrue(client("""{"success":true,"status":"ready"}""", requests = requests).checkHealth(central).isSuccess)
        val envelope = SmsFallbackEnvelope.encode("09120000001", now, "54321", config.authHeaderValue)
        assertTrue(client(response, requests = requests).relayGatewaySms("09120000001", envelope, central).isSuccess)

        assertEquals(listOf("http://87.107.160.251/api/v1/otp/sms-forwarder",
            "http://87.107.160.251/api/v1/otp/sms-forwarder", "http://87.107.160.251/api/v1/otp/sms-gateway"),
            requests.map { it.url.toString() })
        assertTrue(BarProContract.isCleartext(central))
    }

    @Test fun onlyBareCentralDriverPathsAreAutomaticallyScoped() = runBlocking {
        val requests = mutableListOf<Request>()
        val response = """{"success":true,"status":"success","otp_detected":true}"""
        val sender = client(response, requests = requests)
        val foreign = config.copy(authHeaderValue = "a".repeat(64))
        val central = foreign.copy(endpointUrl = "http://87.107.160.251/api/v1/otp/sms-forwarder")
        for (saved in listOf(foreign, central)) {
            assertTrue(sender.forwardMessage("20007777", "کد ورود: 54321", System.currentTimeMillis(), saved).isSuccess)
        }
        assertEquals(foreign.endpointUrl, requests[0].url.toString())
        val path = if (BuildConfig.APP_ROLE == "DRIVER") "${central.endpointUrl}/09120000001" else central.endpointUrl
        assertEquals(path, requests[1].url.toString())
    }

    @Test fun testRelayGatewaySmsDispatchesToSmsGatewayEndpoint() = runBlocking {
        val requests = mutableListOf<Request>()
        val envelope = SmsFallbackEnvelope.encode("09120000001", 1800000000000, "54321", config.authHeaderValue)
        val result = client("""{"success":true,"status":"success","otp_detected":true,"is_duplicate":false}""", requests = requests)
            .relayGatewaySms(sender = "09120000001", envelopeText = envelope, config = config)

        assertTrue(result.isSuccess)
        val request = requests.single()
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", request.url.toString())
        assertEquals(config.authHeaderValue, request.header(BarProContract.TOKEN_HEADER))

        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val json = JSONObject(buffer.readUtf8())
        assertEquals("09120000001", json.getString("from"))
        assertEquals(envelope, json.getString("text"))
        assertEquals("54321", result.otpCode)
    }

    @Test fun testResolveGatewayUrlHandlesStandardAndPathBasedEndpoints() {
        val c = client("{}")
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", c.resolveGatewayUrl("https://barpro.test/api/v1/otp/sms-forwarder"))
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", c.resolveGatewayUrl("https://barpro.test/api/v1/otp/sms-forwarder/09120000001"))
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", c.resolveGatewayUrl("https://barpro.test/api/v1/otp/webhook/09120000001"))
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", c.resolveGatewayUrl("https://barpro.test/api/v1/otp/webhook"))
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", c.resolveGatewayUrl("https://barpro.test/api/v1/otp/sms-gateway"))
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", c.resolveGatewayUrl("https://barpro.test/api/v1/otp"))
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", c.resolveGatewayUrl("https://barpro.test"))
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", c.resolveGatewayUrl("https://barpro.test/"))
        assertEquals("http://192.168.1.100:8000/api/v1/otp/sms-gateway", c.resolveGatewayUrl("http://192.168.1.100:8000"))
        assertEquals("http://87.107.160.251/api/v1/otp/sms-gateway", c.resolveGatewayUrl(""))
    }

    @Test fun testRelayGatewaySmsNormalizesInternationalSenderNumber() = runBlocking {
        val requests = mutableListOf<Request>()
        val envelope = SmsFallbackEnvelope.encode("09120000001", 1800000000000, "54321", config.authHeaderValue)
        val pathConfig = config.copy(endpointUrl = "https://barpro.test/api/v1/otp/sms-forwarder/09120000001")
        val result = client("""{"success":true,"status":"success","otp_detected":true,"is_duplicate":false}""", requests = requests)
            .relayGatewaySms(sender = "+989120000001", envelopeText = envelope, config = pathConfig)

        assertTrue(result.isSuccess)
        val request = requests.single()
        assertEquals("https://barpro.test/api/v1/otp/sms-gateway", request.url.toString())
        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val json = JSONObject(buffer.readUtf8())
        assertEquals("09120000001", json.getString("from"))
    }
}
