package com.example

import android.app.Application
import com.example.enrollment.HubBootstrapWorker
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HubBootstrapWorkerTest {

    @Test fun bootstrapProofWorkIsDelayedToCoalesceDuplicateBroadcasts() {
        val request = HubBootstrapWorker.bootstrapWorkRequest("09120000001", "a".repeat(43), 123_456L)
        assertEquals(5_000L, request.workSpec.initialDelay)
        assertEquals("09120000001", request.workSpec.input.getString("origin"))
        assertEquals("a".repeat(43), request.workSpec.input.getString("nonce"))
        assertEquals(123_456L, request.workSpec.input.getLong("expires", 0L))
    }
}
