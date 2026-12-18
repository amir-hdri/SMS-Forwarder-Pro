package com.example.network

import android.content.Context
import kotlin.math.abs

/**
 * Calibrates the comparison clock against the server's Date header. SMS timestamps are independent
 * of this estimate and are never replaced when a phone clock changes or a request fails.
 */
object ServerClock {
    private const val PREFS_NAME = "barpro_server_clock"
    private const val KEY_SKEW_MS = "clock_skew_ms"
    private const val KEY_CALIBRATED_HOST = "calibrated_host"
    private const val MIN_SIGNIFICANT_SKEW_MS = 30_000L
    private const val RESET_SKEW_THRESHOLD_MS = 15_000L
    private const val MAX_ACCEPTED_SKEW_MS = 24L * 3600L * 1000L

    @Volatile
    private var memorySkewMs: Long = 0L

    @Volatile
    private var initializedFromPrefs: Boolean = false

    fun observeHttpDate(
        context: Context?,
        serverDateMs: Long?,
        host: String? = null,
        systemNowMs: Long = System.currentTimeMillis()
    ) {
        if (serverDateMs == null || serverDateMs <= 0L) return
        val delta = serverDateMs - systemNowMs
        if (abs(delta) > MAX_ACCEPTED_SKEW_MS) return

        val nextSkew = when {
            abs(delta) <= RESET_SKEW_THRESHOLD_MS -> 0L
            abs(delta) >= MIN_SIGNIFICANT_SKEW_MS -> delta
            else -> return
        }
        memorySkewMs = nextSkew
        if (context != null) {
            runCatching {
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_SKEW_MS, nextSkew)
                    .apply { if (!host.isNullOrBlank()) putString(KEY_CALIBRATED_HOST, host) }
                    .apply()
                initializedFromPrefs = true
            }
        }
    }

    fun currentSkewMs(context: Context? = null): Long {
        if (!initializedFromPrefs && context != null) {
            runCatching {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                memorySkewMs = prefs.getLong(KEY_SKEW_MS, 0L)
                initializedFromPrefs = true
            }
        }
        return memorySkewMs
    }

    fun calibratedNow(context: Context? = null, systemNowMs: Long = System.currentTimeMillis()): Long =
        systemNowMs + currentSkewMs(context)

    fun resetForTest(context: Context? = null) {
        memorySkewMs = 0L
        initializedFromPrefs = false
        if (context != null) {
            runCatching {
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().clear().commit()
            }
        }
    }
}
