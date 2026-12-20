package app.sbridge.android

/** Two independent PCM clocks. Receiver frames can be either 10 or 20 ms. */
internal class GuidedFeedback(private val clip: ByteArray, start: Long) {
    val duration = clip.size * 20L / AudioBridge.FRAME_BYTES
    private val deadline = start + duration + 1000
    private var sim = 0
    private var receiver = 0

    fun play(frame: ByteArray, toSim: Boolean, now: Long): Boolean {
        val position = if (toSim) sim else receiver
        if (now >= deadline || position >= clip.size) return false
        val end = minOf(clip.size, position + frame.size)
        clip.copyInto(frame, 0, position, end)
        frame.fill(0, end - position)
        if (toSim) sim = end else receiver = end
        return true
    }
}
