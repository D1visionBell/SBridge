package app.sbridge.receiver

import app.sbridge.android.LanAudioPath
import app.sbridge.android.LanAudioStability
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanAudioStabilityTest {
    private val firstPath = LanAudioPath(ip(10), ip(20))

    @Test fun briefProofsAfterFallbackKeepAudioOnBluetooth() {
        val stability = LanAudioStability()
        val originalMediaAt = stability.mediaAt(1_000, firstPath)
        assertEquals(1_300L, originalMediaAt)

        assertFalse(stability.routeLost(10_000, originalMediaAt, firstPath))
        val firstRecoveryAt = stability.mediaAt(10_100, firstPath)
        assertEquals(12_500L, firstRecoveryAt)
        assertFalse(stability.routeLost(10_450, firstRecoveryAt, firstPath))
        assertEquals(12_900L, stability.mediaAt(10_500, firstPath))
    }

    @Test fun repeatedShortLivedReturnsHoldTheSameIpPairOnBluetooth() {
        val stability = LanAudioStability()
        assertFalse(stability.routeLost(500, stability.mediaAt(0, firstPath), firstPath))
        val retriedAt = stability.mediaAt(700, firstPath)
        assertTrue(stability.routeLost(retriedAt + 1_000, retriedAt, firstPath))
        assertEquals(Long.MAX_VALUE, stability.mediaAt(20_000, firstPath))
        assertEquals(21_200L, stability.mediaAt(20_000, firstPath.copy(local = ip(11))))
        assertEquals(21_200L, stability.mediaAt(20_000, firstPath.copy(remote = ip(21))))
    }

    @Test fun aSustainedRecoveryClearsThatPathHistory() {
        val stability = LanAudioStability()
        stability.routeLost(500, stability.mediaAt(0, firstPath), firstPath)
        val recoveredAt = stability.mediaAt(1_000, firstPath)
        assertFalse(stability.routeLost(recoveredAt + 15_000, recoveredAt, firstPath))
        assertEquals(21_200L, stability.mediaAt(20_000, firstPath))
    }

    @Test fun transientSendFailuresKeepTheRouteButConsecutiveFailuresDropIt() {
        val stability = LanAudioStability()
        assertFalse(stability.sendFailed())
        assertFalse(stability.sendFailed())
        stability.packetSent()
        assertFalse(stability.sendFailed())
        assertFalse(stability.sendFailed())
        assertTrue(stability.sendFailed())
        stability.routeLost(500, 300, firstPath)
        assertFalse(stability.sendFailed())
    }

    private fun ip(host: Int): InetAddress = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, host.toByte()))
}
