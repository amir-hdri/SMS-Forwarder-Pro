package com.example

import android.app.Application
import com.example.data.model.ForwardConfig
import com.example.data.repository.DriverHeartbeatGate
import com.example.enrollment.BootstrapProofDebounce
import com.example.enrollment.performHeartbeatWithImmediateRetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase1ActivationTest {

    @Test fun heartbeatGateRecordsOnlySuccessfulPings() {
        val gate = DriverHeartbeatGate()
        val config = ForwardConfig()
        assertFalse(gate.isFresh(config, 1_000L))
        gate.record(config, success = false, nowElapsedMs = 1_000L)
        assertFalse("a failed ping must not suppress the immediate retry", gate.isFresh(config, 2_000L))
        gate.record(config, success = true, nowElapsedMs = 2_000L)
        assertTrue(gate.isFresh(config, 2_000L + 29_999L))
        assertFalse(gate.isFresh(config, 2_000L + 30_000L))
        assertFalse(gate.isFresh(config.copy(driverPhone = "09120000009"), 3_000L))
    }

    @Test fun heartbeatImmediateRetryStopsAtFirstSuccess() = runBlocking {
        var calls = 0
        val ok = performHeartbeatWithImmediateRetry(wait = {}) { calls++; calls >= 3 }
        assertTrue(ok)
        assertEquals(3, calls)
    }

    @Test fun heartbeatImmediateRetryIsBounded() = runBlocking {
        var calls = 0
        val ok = performHeartbeatWithImmediateRetry(wait = {}) { calls++; false }
        assertFalse(ok)
        assertEquals(3, calls)
    }

    @Test fun heartbeatRetryPropagatesCancellation() = runBlocking {
        var calls = 0
        try {
            performHeartbeatWithImmediateRetry(wait = {}) {
                calls++
                throw CancellationException("stopped")
            }
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
        }
        assertEquals(1, calls)
    }

    @Test fun duplicateBootstrapProofBroadcastsAreDebounced() {
        BootstrapProofDebounce.resetForTest()
        assertTrue(BootstrapProofDebounce.tryAcquire("09120000001\nBPA1#abc", 10_000L))
        assertFalse(BootstrapProofDebounce.tryAcquire("09120000001\nBPA1#abc", 12_000L))
        assertTrue(BootstrapProofDebounce.tryAcquire("09120000002\nBPA1#abc", 12_000L))
        BootstrapProofDebounce.resetForTest()
        assertTrue(BootstrapProofDebounce.tryAcquire("09120000001\nBPA1#abc", 10_000L))
        assertTrue(BootstrapProofDebounce.tryAcquire("09120000001\nBPA1#abc", 10_000L + 60_000L))
    }
}
