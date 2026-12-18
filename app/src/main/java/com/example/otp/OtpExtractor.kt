package com.example.otp

import com.example.utils.SmsParser

data class OtpResult(
    val code: String?,
    val confidence: Float,
    val matchedPattern: String,
    val sender: String,
    val originalMessage: String,
    val timestamp: Long
)

/** Five digits require an OTP label; coordinated legacy six-digit templates remain supported. */
object OtpExtractor {
    fun normalizeDigits(input: String): String = SmsParser.normalizeDigits(input)

    private val keyword = """کد\s*(?:تایید|تأیید|تائید|ورود|فعالسازی|فعال\s*سازی|احراز|اعتبار|یک\s*بار\s*مصرف|یکبار\s*مصرف|امنیتی|مجوز|صدور|ثبت)|رمز\s*(?:یک\s*بار\s*مصرف|یکبار\s*مصرف|ورود|موقت|اعتبار|تایید|تأیید|تائید)|(?:verification|security|login|auth)\s*(?:otp\s*)?code|otp(?:\s*code)?"""
    private val forward = Regex("(?:" + keyword + """)[^0-9]{0,60}(?<![0-9])([0-9]{5,6})(?![0-9])""", RegexOption.IGNORE_CASE)
    private val reverse = Regex("""(?<![0-9])([0-9]{5,6})(?![0-9])[^0-9]{0,25}(?:""" + keyword + ")", RegexOption.IGNORE_CASE)
    private val labeledCode = Regex("""کد\s*[:=]\s*([0-9]{5,6})(?![0-9])""")
    private val sixDigitCode = Regex("""(?<![0-9])([0-9]{6})(?![0-9])""")

    fun extractUtcMsOtp(text: String, sender: String = ""): String? {
        val clean = normalizeDigits(text).replace("\u200f", "").replace("\u200e", "")
        if (clean.contains("رمز دوم")) return null
        if (!SmsParser.isAllowedSenderForContent(sender, clean)) return null
        forward.find(clean)?.let { return it.groupValues[1] }
        reverse.find(clean)?.let { return it.groupValues[1] }
        if (listOf("رهگیری", "ردیابی", "شماره بارنامه", "بارنامه شماره", "ثبت شد", "صادر شد", "ثبت گردید", "صادر گردید").any { clean.contains(it) })
            return null
        labeledCode.find(clean)?.let { return it.groupValues[1] }
        return sixDigitCode.find(clean)?.groupValues?.get(1)
    }

    /**
     * Extracts an OTP without enforcing the sender whitelist.
     * Use for Hub relay mode where any sender is acceptable.
     */
    fun extractUtcMsOtpNoSenderGate(text: String): String? {
        val clean = normalizeDigits(text).replace("\u200f", "").replace("\u200e", "")
        if (clean.contains("رمز دوم")) return null
        forward.find(clean)?.let { return it.groupValues[1] }
        reverse.find(clean)?.let { return it.groupValues[1] }
        if (listOf("رهگیری", "ردیابی", "شماره بارنامه", "بارنامه شماره", "ثبت شد", "صادر شد", "ثبت گردید", "صادر گردید").any { clean.contains(it) })
            return null
        labeledCode.find(clean)?.let { return it.groupValues[1] }
        return sixDigitCode.find(clean)?.groupValues?.get(1)
    }

    fun extractOtp(rawMessage: String): String? = extractUtcMsOtp(rawMessage)

    fun extractOtp(sender: String, rawMessage: String, timestamp: Long = System.currentTimeMillis()): OtpResult {
        val code = extractUtcMsOtp(rawMessage, sender)
        return OtpResult(code, if (code != null) 0.95f else 0f, if (code != null) "Contextual OTP" else "None",
            sender, rawMessage, timestamp)
    }
}
