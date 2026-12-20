package app.sbridge.android

import app.sbridge.android.DirectCallPaths.*
import app.sbridge.android.DirectCallPaths.Port.*
import org.junit.Assert.assertEquals
import org.junit.Test

class DirectCallPathsTest {
    private val capture = Patch(listOf(RX), listOf(MIX))
    private val injection = Patch(listOf(MIX), listOf(TX))
    private val playback = Patch(listOf(RX), listOf(DEVICE))
    private val mic = Patch(listOf(DEVICE), listOf(TX))
    private val redirected = listOf(capture, injection, Patch(listOf(MIX), listOf(DEVICE)))

    @Test fun distinguishDirectTelephonyPatchesFromUnrelatedMixerOutput() {
        assertEquals(NONE, DirectCallPaths.inspect(redirected))
        assertEquals(BOTH, DirectCallPaths.inspect(redirected + playback + mic))
        assertEquals(MICROPHONE, DirectCallPaths.inspect(redirected + mic))
        assertEquals(PLAYBACK, DirectCallPaths.inspect(redirected + playback))
        assertEquals(BOTH, DirectCallPaths.inspect(listOf(
            Patch(listOf(RX), listOf(MIX, DEVICE)), Patch(listOf(MIX, DEVICE), listOf(TX)))))
    }

    @Test fun incompleteOrInvalidGraphsNeverCountAsIsolation() {
        assertEquals(UNKNOWN, DirectCallPaths.inspect(emptyList()))
        assertEquals(UNKNOWN, DirectCallPaths.inspect(listOf(capture)))
        assertEquals(UNKNOWN, DirectCallPaths.inspect(listOf(injection)))
        assertEquals(UNKNOWN, DirectCallPaths.inspect(redirected + Patch(listOf(RX), emptyList())))
        assertEquals(UNKNOWN, DirectCallPaths.inspect(redirected + Patch(listOf(TX), listOf(RX))))
    }

    @Test fun bothReadingsMustAgree() {
        for (path in DirectCallPaths.entries) {
            assertEquals(path, DirectCallPaths.decode(path.wire))
            assertEquals(path, path.confirmedBy(path))
            if (path != NONE) assertEquals(UNKNOWN, path.confirmedBy(NONE))
        }
        assertEquals(UNKNOWN, DirectCallPaths.decode(99))
        assertEquals(UNKNOWN, NONE.confirmedBy(MICROPHONE))
    }
}
