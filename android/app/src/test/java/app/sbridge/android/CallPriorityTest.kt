package app.sbridge.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPriorityTest {
    @Test fun queuedAudioInterleavesWithBulkButDoesNotDisplaceCallControl() {
        for (after in listOf(false, true)) {
            for (depth in 1..AudioBridge.LIVE_QUEUE_FRAMES) {
                assertTrue(audioBeforeControl(false, after, depth, snapshotInProgress = true))
                assertFalse(audioBeforeControl(false, after, depth, snapshotInProgress = false))
            }
        }
        assertFalse(audioBeforeControl(true, afterAudio = true, queuedAudio = 1))
    }

    @Test fun anUrgentCommandBehindAPartialFrameStillGetsThroughUnderLoad() {
        var fragments = 10
        var sentAudio = 0
        var afterAudio = false
        repeat(20) {
            afterAudio = audioBeforeControl(false, afterAudio, 5, snapshotInProgress = fragments > 0, urgentWaiting = true)
            if (afterAudio) sentAudio++ else fragments--
        }
        assertEquals(0, fragments)
        assertEquals(10, sentAudio)
        assertFalse(audioBeforeControl(false, afterAudio, 5, urgentWaiting = true))
    }

    @Test fun bulkBatchSizeTracksTheLinkWithoutReducingLanThroughput() {
        assertEquals(512, snapshotBatchBytes(20, false))
        assertEquals(800, snapshotBatchBytes(100, false))
        assertEquals(1440, snapshotBatchBytes(180, false))
        assertEquals(12_000, snapshotBatchBytes(20, true))
    }

    @Test fun largeSyncYieldsAndResumesWithoutLosingOrDuplicatingFrames() {
        val frames = (0..1002).toList()
        val sent = mutableListOf<Int>()
        var next = 0
        while (next < frames.size) {
            val before = next
            assertEquals(before, enqueueSnapshotFrames(frames, before, 1) { false })
            next = enqueueSnapshotFrames(frames, before, 1) { sent.addAll(it) }
            assertEquals(minOf(before + 4, frames.size), next)
        }
        assertEquals(frames, sent)
    }

    @Test fun failedQueueAndCallbackLossRequireFreshStableAudio() {
        val route = RouteStability(2_000)
        for (now in 0L until 2000L step 20) assertFalse(route.observe(now, true, 0))
        route.receivedUplink()
        assertTrue(route.authenticatedUplink)
        assertFalse(route.observe(2000, false, 0))
        assertFalse(route.authenticatedUplink)
        for (now in 2020L until 4020L step 20) assertFalse(route.observe(now, true, 0))
        for (now in 4020L until 6020L step 20) assertFalse(route.observe(now, true, 1))
        assertFalse(route.authenticatedUplink)
        route.receivedUplink()
        assertTrue(route.observe(6020, true, 1))
        assertTrue(route.authenticatedUplink)
    }

    @Test fun aLongGapCannotMakeASinglePacketLookStable() {
        val route = RouteStability(2_000)
        assertFalse(route.observe(0, true, 0))
        for (now in 8000L until 10000L step 40) assertFalse(route.observe(now, true, 0))
        assertTrue(route.observe(10000, true, 0))
        assertFalse(RouteStability(2_000).observe(10040, true, 0))
    }
}
