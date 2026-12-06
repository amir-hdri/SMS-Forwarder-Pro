package com.example

import android.app.Application
import android.content.BroadcastReceiver
import android.os.Bundle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import com.example.data.local.AppDatabase
import com.example.data.model.AuthType
import com.example.data.model.ForwardConfig
import com.example.data.repository.SmsForwardRepository
import com.example.enrollment.HubBootstrapWorker
import com.example.network.BarProContract
import com.example.receiver.SmsReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
import org.robolectric.shadows.ShadowBroadcastPendingResult
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class HubDirectProofReceiverTest {
    @get:Rule val secureStorage = SecureStorageTestRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val repositoryField = SmsForwardRepository::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
    private val defaultManagerField = WorkManagerImpl::class.java.getDeclaredField("sDefaultInstance").apply { isAccessible = true }
    private var previousRepository: Any? = null
    private var previousManager: Any? = null
    private var manager: WorkManagerImpl? = null
    private val workManagerTasks = LinkedBlockingQueue<Runnable>()
    private val workerTasks = LinkedBlockingQueue<Runnable>()
    private var database: AppDatabase? = null
    private lateinit var repository: SmsForwardRepository
    private var endpoint: OwnedHubTlsServer? = null

    @Before fun prepare() = runBlocking(Dispatchers.IO) {
        previousRepository = repositoryField.get(null)
        previousManager = defaultManagerField.get(null)
        defaultManagerField.set(null, null)
        WorkManagerImpl.setDelegate(null)
        WorkManager.initialize(
            context,
            Configuration.Builder()
                .setTaskExecutor(Executor { workManagerTasks.add(it) })
                .setExecutor(Executor { workerTasks.add(it) })
                .build()
        )
        manager = WorkManager.getInstance(context) as WorkManagerImpl
        while (true) (workManagerTasks.poll() ?: break).run()

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database = db
        repository = SmsForwardRepository(db, appContext = context)
        repositoryField.set(null, repository)

        val tlsServer = OwnedHubTlsServer()
        endpoint = tlsServer
        HubBootstrapWorker.clientFactory = { tlsServer.client }

        val config = ForwardConfig(
            endpointUrl = tlsServer.root + "/api/v1/otp/sms-forwarder",
            authType = AuthType.CUSTOM_HEADER,
            authHeaderKey = BarProContract.TOKEN_HEADER,
            authHeaderValue = "synthetic-owned-hub-credential-only",
            forwarderSecret = "synthetic-owned-hub-credential-only",
            deviceIdentifier = "synthetic-hub-device-one",
            setupCompleted = true,
            isMasterEnabled = true,
            userConsentGiven = true
        )
        repository.saveConfig(config)
    }

    @After fun close() {
        HubBootstrapWorker.clientFactory = { okhttp3.OkHttpClient() }
        endpoint?.close()
        database?.close()
        repositoryField.set(null, previousRepository)
        manager?.workDatabase?.close()
        WorkManagerImpl.setDelegate(null)
        defaultManagerField.set(null, previousManager)
    }

    private fun pending(): BroadcastReceiver.PendingResult {
        val create = ShadowBroadcastPendingResult::class.java.getDeclaredMethod(
            "create",
            Int::class.javaPrimitiveType,
            String::class.java,
            Bundle::class.java,
            Boolean::class.javaPrimitiveType
        )
        create.isAccessible = true
        return create.invoke(null, 0, null, null, false) as BroadcastReceiver.PendingResult
    }

    private fun drainWorkManagerTasks() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline) {
            val next = workManagerTasks.poll(30, TimeUnit.MILLISECONDS) ?: break
            next.run()
        }
    }

    @Test fun smsReceiverProvesImmediatelyEvenWhenWorkManagerExecutorIsPausedAndCancelsRedundantWork() = runBlocking(Dispatchers.IO) {
        val provedPayloads = CopyOnWriteArrayList<JSONObject>()
        endpoint!!.server.createContext("/api/v1/otp/bootstrap/prove") { exchange ->
            provedPayloads.add(JSONObject(exchange.requestBody.readBytes().toString(Charsets.UTF_8)))
            val body = """{"status":"proved"}"""
            exchange.sendResponseHeaders(200, body.length.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }

        val nonce = "A".repeat(43)
        val receiver = SmsReceiver()
        val pendingResult = pending()
        BroadcastReceiver::class.java.getDeclaredField("mPendingResult")
            .apply { isAccessible = true }
            .set(receiver, pendingResult)
        val finished = shadowOf(pendingResult).future

        receiver.enqueueActivation(context, "+989183739439", "BPA1#$nonce")
        drainWorkManagerTasks()
        finished.get(5, TimeUnit.SECONDS)
        drainWorkManagerTasks()

        assertTrue("Worker executor must remain unused because direct proof already succeeded", workerTasks.isEmpty())
        assertEquals(1, provedPayloads.size)
        assertEquals("09183739439", provedPayloads.single().getString("origin"))
        assertEquals(nonce, provedPayloads.single().getString("nonce"))

        val workId = manager!!.workDatabase.workSpecDao().getAllWorkSpecIds().single()
        val spec = manager!!.workDatabase.workSpecDao().getWorkSpec(workId)!!
        assertEquals(WorkInfo.State.CANCELLED, spec.state)
    }

    @Test fun smsReceiverPreservesEnqueuedRetryWorkWhenDirectProofHitsServer503() = runBlocking(Dispatchers.IO) {
        val attempts = AtomicInteger(0)
        endpoint!!.server.createContext("/api/v1/otp/bootstrap/prove") { exchange ->
            attempts.incrementAndGet()
            exchange.sendResponseHeaders(503, 0)
            exchange.responseBody.close()
        }

        val nonce = "B".repeat(43)
        val receiver = SmsReceiver()
        val pendingResult = pending()
        BroadcastReceiver::class.java.getDeclaredField("mPendingResult")
            .apply { isAccessible = true }
            .set(receiver, pendingResult)
        val finished = shadowOf(pendingResult).future

        receiver.enqueueActivation(context, "+989177168859", "BPA1#$nonce")
        drainWorkManagerTasks()
        finished.get(5, TimeUnit.SECONDS)

        assertTrue("Direct proof should have attempted at least once before deferring", attempts.get() >= 1)
        val workId = manager!!.workDatabase.workSpecDao().getAllWorkSpecIds().single()
        val spec = manager!!.workDatabase.workSpecDao().getWorkSpec(workId)!!
        assertEquals(WorkInfo.State.ENQUEUED, spec.state)
    }
}
