package com.example.enrollment

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.BuildConfig
import com.example.data.model.ForwardConfig
import com.example.data.repository.SmsForwardRepository
import com.example.network.BarProContract
import com.example.network.ManagedTransport
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal enum class DirectProofOutcome {
    PROVED,
    RETRYABLE,
    PERMANENT_FAILURE,
    SKIPPED
}

/** Only SmsReceiver enqueues/invokes this proof; notification text cannot assert a carrier origin. */
class HubBootstrapWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (BuildConfig.APP_ROLE != "HUB") return Result.failure()
        if (System.currentTimeMillis() >= inputData.getLong("expires", 0)) return Result.failure()
        val origin = inputData.getString("origin") ?: return Result.failure()
        val nonce = inputData.getString("nonce") ?: return Result.failure()
        return when (proveOnce(applicationContext, origin, nonce)) {
            DirectProofOutcome.PROVED -> Result.success()
            DirectProofOutcome.RETRYABLE -> Result.retry()
            DirectProofOutcome.PERMANENT_FAILURE, DirectProofOutcome.SKIPPED -> Result.failure()
        }
    }

    companion object {
        @androidx.annotation.VisibleForTesting
        internal var clientFactory: () -> okhttp3.OkHttpClient = { okhttp3.OkHttpClient() }

        internal fun uniqueWorkName(origin: String, nonce: String): String {
            val id = MessageDigest.getInstance("SHA-256").digest("$origin\n$nonce".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            return "hub-bootstrap-$id"
        }

        internal const val INITIAL_DELAY_MS = 5_000L

        /**
         * The delayed unique work coalesces duplicate broadcasts: enqueueUniqueWork
         * with KEEP discards redeliveries while this request is still pending, and
         * the receiver's immediate proof cancels it when it already succeeded.
         */
        @androidx.annotation.VisibleForTesting
        internal fun bootstrapWorkRequest(origin: String, nonce: String, expiresAtMs: Long): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<HubBootstrapWorker>()
                .setInitialDelay(INITIAL_DELAY_MS, TimeUnit.MILLISECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("origin" to origin, "nonce" to nonce, "expires" to expiresAtMs))
                .build()

        /** Network acquisition can suspend while the operator stops forwarding or replaces the private Hub profile. */
        private suspend fun hasCurrentAuthority(repository: SmsForwardRepository, expected: ForwardConfig): Boolean {
            val current = repository.getConfig()
            return current.isMasterEnabled && current.userConsentGiven &&
                current.deviceIdentifier == expected.deviceIdentifier &&
                BarProContract.token(current) == BarProContract.token(expected) &&
                ManagedTransport.endpoint(current.endpointUrl.trim()) ==
                ManagedTransport.endpoint(expected.endpointUrl.trim())
        }

        internal suspend fun proveOnce(context: Context, origin: String, nonce: String): DirectProofOutcome {
            if (BuildConfig.APP_ROLE != "HUB") return DirectProofOutcome.PERMANENT_FAILURE
            val appContext = context.applicationContext
            return try {
                val repository = SmsForwardRepository.getInstance(appContext)
                val config = repository.getConfig()
                if (!config.isMasterEnabled || !config.userConsentGiven) return DirectProofOutcome.PERMANENT_FAILURE
                val rawEndpoint = config.endpointUrl.trim().ifBlank { BuildConfig.DEFAULT_ENDPOINT_URL.trim() }
                val effectiveConfig = if (rawEndpoint == config.endpointUrl) config else config.copy(endpointUrl = rawEndpoint)
                val server = EnrollmentContract.trustedServer(rawEndpoint)
                if (com.example.network.CellularEgress.isVpnActive(appContext)) {
                    val egress = com.example.network.CellularEgress.acquire(appContext, timeoutMs = 4000L)
                    if (egress != null) {
                        egress.use { session ->
                            if (!hasCurrentAuthority(repository, effectiveConfig)) return DirectProofOutcome.PERMANENT_FAILURE
                            BootstrapClient(
                                server,
                                session.bind(clientFactory()),
                                poolConnections = false,
                                appContext = appContext
                            ).prove(origin, nonce, BarProContract.token(effectiveConfig))
                        }
                        return DirectProofOutcome.PROVED
                    }
                }
                if (!hasCurrentAuthority(repository, effectiveConfig)) return DirectProofOutcome.PERMANENT_FAILURE
                BootstrapClient(
                    server,
                    clientFactory(),
                    poolConnections = false,
                    appContext = appContext
                ).prove(origin, nonce, BarProContract.token(effectiveConfig))
                DirectProofOutcome.PROVED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: BootstrapHttpException) {
                if (error.code in setOf(401, 403, 410, 422)) DirectProofOutcome.PERMANENT_FAILURE
                else DirectProofOutcome.RETRYABLE
            } catch (_: Exception) {
                DirectProofOutcome.RETRYABLE
            }
        }

        /** Immediate carrier-proof attempt directly from SmsReceiver without waiting on JobScheduler/WorkManager. */
        internal suspend fun proveDirect(context: Context, origin: String, message: String): DirectProofOutcome {
            if (BuildConfig.APP_ROLE != "HUB") return DirectProofOutcome.SKIPPED
            val proof = BootstrapSms.parse(origin, message) ?: return DirectProofOutcome.SKIPPED
            val repository = SmsForwardRepository.getInstance(context.applicationContext)
            val config = runCatching { repository.getConfig() }.getOrNull() ?: return DirectProofOutcome.SKIPPED
            if (!config.isMasterEnabled || !config.userConsentGiven || BarProContract.token(config).isBlank()) {
                return DirectProofOutcome.SKIPPED
            }
            return proveOnce(context.applicationContext, proof.first, proof.second)
        }

        fun enqueue(context: Context, origin: String, message: String): Operation? {
            val proof = BootstrapSms.parse(origin, message) ?: return null
            // A typed-phone challenge may arrive first from the wrong SIM.
            // Preserve each actual carrier origin independently, while the
            // same normalized origin/nonce remains an idempotent handoff.
            val request = bootstrapWorkRequest(
                proof.first, proof.second, System.currentTimeMillis() + 900_000
            )
            return WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueWorkName(proof.first, proof.second), ExistingWorkPolicy.KEEP, request
            )
        }
    }
}
