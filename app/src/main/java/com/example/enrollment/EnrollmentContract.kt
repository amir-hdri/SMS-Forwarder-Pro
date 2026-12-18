package com.example.enrollment

import com.example.data.model.AuthType
import com.example.data.model.ForwardConfig
import com.example.network.BarProContract
import com.example.utils.SmsParser
import java.net.URI
import java.net.URLDecoder
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

// Deliberately no data-class toString: neither a ticket nor a credential belongs in logs.
class EnrollmentLink(val ticket: String, val server: HttpUrl)
class EnrollmentCredentials(
    val driverPhone: String,
    val endpointUrl: String,
    val webhookToken: String,
    val hubMci: String,
    val hubIrancell: String,
    val driverName: String = ""
) {
    fun applyTo(config: ForwardConfig, deviceId: String): ForwardConfig = config.copy(
        driverPhone = driverPhone,
        driverFullName = driverName.ifBlank {
            if (SmsParser.normalizePhoneNumber(config.driverPhone) == SmsParser.normalizePhoneNumber(driverPhone)) {
                config.driverFullName
            } else ""
        },
        endpointUrl = endpointUrl,
        authType = AuthType.CUSTOM_HEADER, authHeaderKey = BarProContract.TOKEN_HEADER,
        authHeaderValue = webhookToken, forwarderSecret = webhookToken,
        fallbackServerPhoneNumber = hubMci, hubIrancellPhoneNumber = hubIrancell,
        deviceIdentifier = deviceId, primarySmsRelayEnabled = true,
        isEncryptionEnabled = false, allowCleartextTransport = endpointUrl.startsWith("http://"),
        setupCompleted = true, userConsentGiven = true, isMasterEnabled = true,
        healthCheckIntervalMinutes = 5,
        showForegroundNotification = true
    )

    internal fun document(): String = JSONObject().apply {
        put("protocol", EnrollmentContract.PROTOCOL)
        put("driver_phone", driverPhone)
        put("endpoint_url", endpointUrl)
        put("webhook_token", webhookToken)
        put("hub_phone_mci", hubMci)
        put("hub_phone_irancell", hubIrancell)
        if (driverName.isNotBlank()) put("driver_name", driverName)
    }.toString()
}

object EnrollmentContract {
    const val PROTOCOL = "barpro-driver-v1"

    /** Full-name equality accepts common Persian keyboard forms, never partial/fuzzy identity. */
    private fun normalizedName(value: String): String = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
        .replace('ي', 'ی').replace('ى', 'ی').replace('ك', 'ک')
        .replace('آ', 'ا').replace('أ', 'ا').replace('إ', 'ا').replace('ٱ', 'ا')
        .replace('ة', 'ه')
        .replace('\u200c', ' ')
        .replace(Regex("[\u064b-\u065f\u0670]"), "")
        .replace(Regex("[\\s\\p{Z}]+"), " ").trim()

    fun requireNameMatch(credentials: EnrollmentCredentials, requestedName: String) {
        if (requestedName.isBlank()) return
        val requested = normalizedName(requestedName)
        val registered = normalizedName(credentials.driverName)
        if (requested.isEmpty() || registered.isEmpty() || requested != registered) throw DriverNameMismatchException()
    }

    fun isEnrolledDriver(config: ForwardConfig): Boolean {
        val phone = SmsParser.normalizePhoneNumber(config.driverPhone)
        return config.setupCompleted && phone.matches(Regex("09[0-9]{9}")) &&
            BarProContract.token(config).matches(Regex("[0-9a-f]{64}")) &&
            config.endpointUrl.toHttpUrlOrNull()?.encodedPath == "${BarProContract.PATH}/$phone"
    }

    /** Persisted activation identity distinguishes imported Hub routes from pre-enrollment defaults. */
    fun hubNumbers(config: ForwardConfig, buildMci: String, buildIrancell: String): com.example.utils.HubNumbers {
        val enrolled = isEnrolledDriver(config)
        return if (enrolled) com.example.utils.HubNumbers(config.fallbackServerPhoneNumber, config.hubIrancellPhoneNumber)
        else com.example.utils.CarrierDetector.resolveHubNumbers(buildMci, buildIrancell,
            config.fallbackServerPhoneNumber, config.hubIrancellPhoneNumber)
    }

    private fun origin(url: HttpUrl): String = "${url.scheme}://${url.host}:${url.port}"

    fun trustedServer(defaultEndpoint: String): HttpUrl {
        val url = requireNotNull(defaultEndpoint.toHttpUrlOrNull()) { "Enrollment unavailable" }
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
        return com.example.network.ManagedTransport.canonical(url).newBuilder().encodedPath("/").build()
    }

    fun parseLink(value: String, defaultEndpoint: String): EnrollmentLink {
        require(value.length <= 4096) { "Invalid activation link" }
        val uri = URI(value)
        require(uri.scheme == "barpro-forwarder" && uri.rawAuthority == "enroll" &&
            uri.rawPath.isNullOrEmpty() && uri.rawQuery == null) { "Invalid activation link" }
        val fields = requireNotNull(uri.rawFragment) { "Invalid activation link" }.split('&')
            .map { field ->
                val parts = field.split('=', limit = 2)
                require(parts.size == 2)
                URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts[1], "UTF-8")
            }
        require(fields.size == 2 && fields.map { it.first }.toSet() == setOf("ticket", "server"))
        val ticket = fields.single { it.first == "ticket" }.second
        require(ticket.length in 20..1024 && ticket.all { it.code in 33..126 })
        val server = com.example.network.ManagedTransport.canonical(requireNotNull(fields.single { it.first == "server" }.second.toHttpUrlOrNull()))
        require(server.username.isEmpty() && server.password.isEmpty() && server.query == null &&
            server.fragment == null && server.encodedPath == "/")
        require(origin(server) == origin(trustedServer(defaultEndpoint))) { "Untrusted activation server" }
        return EnrollmentLink(ticket, server)
    }

    fun parseCredentials(document: String, server: HttpUrl): EnrollmentCredentials {
        require(document.length <= 16_384)
        val json = JSONObject(document)
        require(json.getString("protocol") == PROTOCOL)
        val phone = SmsParser.normalizePhoneNumber(json.getString("driver_phone"))
        require(phone.matches(Regex("09[0-9]{9}")))
        val token = json.getString("webhook_token")
        require(token.matches(Regex("[0-9a-f]{64}")))
        val endpoint = com.example.network.ManagedTransport.canonical(requireNotNull(json.getString("endpoint_url").toHttpUrlOrNull()))
        require(origin(endpoint) == origin(com.example.network.ManagedTransport.canonical(server)) && endpoint.username.isEmpty() && endpoint.password.isEmpty() &&
            endpoint.query == null && endpoint.fragment == null)
        // Scoped credentials are never sent to a global or Hub webhook.
        require(endpoint.encodedPath == "${BarProContract.PATH}/$phone")
        fun hub(name: String): String {
            val raw = json.optString(name, "")
            if (raw.isEmpty()) return ""
            val normalized = SmsParser.normalizePhoneNumber(raw)
            require(normalized.matches(Regex("09[0-9]{9}")))
            return normalized
        }
        val mci = hub("hub_phone_mci")
        val irancell = hub("hub_phone_irancell")
        require(mci.isNotEmpty() || irancell.isNotEmpty()) { "No Hub SMS route available" }
        val name = json.optString("driver_name", "")
        return EnrollmentCredentials(phone, endpoint.toString(), token, mci, irancell, name)
    }

    fun permissionsAllowActivation(role: String, receiveSms: Boolean, sendSms: Boolean): Boolean =
        receiveSms && (role != "DRIVER" || sendSms)
}

class DriverNameMismatchException : IllegalArgumentException(
    "نام و نام خانوادگی واردشده با نام تأییدشده ناوگان مطابقت ندارد یا نام تأییدشده دریافت نشده است؛ مشخصات را اصلاح و دوباره تلاش کنید.")
