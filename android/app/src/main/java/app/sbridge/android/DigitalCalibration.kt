package app.sbridge.android

import kotlin.random.Random

/**
 * No acoustic coupling. A receiver pilot travels over the real playback link. A second,
 * independent sequence is verified at VOICE_UPLINK or by a frequency-translating test line.
 * Echo or local sidetone cannot substitute for a translated response.
 */
internal class DigitalCalibration(val revision: Int, random: Random = Random.Default) {
    private val pilot = AcousticCalibration.Leg(600L, random, listen = false)
    private val challenge = AcousticCalibration.Leg(1_600L, random, challenge = true)
    private val monitor = challenge.detector()
    private val reply = challenge.detector(response = true)
    @Volatile private var receivedFrames = 0
    @Volatile var tapRate = 0
        private set
    @Volatile var tapState = "pending"
    @Volatile private var matchedAt = -1L
    val tapScore get() = monitor.best
    val replyScore get() = reply.best
    fun openTap(rate: Int) {
        monitor.reset()
        tapRate = rate
        tapState = "reading"
    }

    fun finishTap(bytes: Int) {
        if (tapState == "reading") tapState = when {
            bytes == 0 -> "no_data"
            monitor.peakRms == 0 -> "silent"
            monitor.peakRms < 6 -> "weak"
            else -> "unmatched"
        }
    }

    fun tapStats() = "hz=$tapRate state=$tapState ${monitor.stats()} matchMs=$matchedAt"
    fun stats() = "decoded=$receivedFrames pilot=${pilot.emitted} sent=$emitted tap=$tap " +
        "${tapStats()} remote=$translated reply=[${reply.stats()}]"
    @Volatile var receiverFlow = false
        private set
    @Volatile var translated = false
        private set
    @Volatile var tap = false
        private set
    val emitted get() = challenge.emitted

    // Called only by the SIM capture worker. Keep the 10/20 ms cadence of the input.
    fun toReceiver(captured: ByteArray, elapsed: Long): ByteArray {
        if (!translated && elapsed in 1_600L until TIMEOUT_MS && reply.accept(captured) && emitted)
            translated = true
        // The pilot is synthetic and cannot prove that the far end sent audio.
        return pilot.process(captured, elapsed)
    }

    // Only successfully decoded Receiver frames count. Their contents never go to the SIM.
    fun toCellular(received: ByteArray?, elapsed: Long): ByteArray {
        if (received != null && received.size == AudioBridge.FRAME_BYTES && ++receivedFrames == 25)
            receiverFlow = true
        return challenge.process(null, elapsed)
    }

    fun observeTap(pcm: ByteArray, elapsed: Long) {
        if (!tap && elapsed in 1_600L until TIMEOUT_MS && monitor.accept(pcm) && emitted) {
            matchedAt = elapsed
            tapState = "matched"
            tap = true
        }
    }

    fun result(elapsed: Long): Int? = when {
        !receiverFlow || !emitted || elapsed >= TIMEOUT_MS -> null
        translated -> AudioBridge.CHECK_DIGITAL_REMOTE
        tap && elapsed >= LOCAL_AT_MS -> AudioBridge.CHECK_DIGITAL_LOCAL
        else -> null
    }

    companion object {
        const val LOCAL_AT_MS = 7_200L
        const val TIMEOUT_MS = 8_000L
        const val CALL_LIMIT_MS = 60_000L
    }
}
