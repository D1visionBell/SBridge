package app.sbridge.android

import java.security.SecureRandom

/** One opt-in turn on an explicitly armed, answered call. Never log the prompt or the reply. */
internal class PezhvakMic(val digits: String, private val created: Long) {
    init { require(valid(digits)) }

    private val expected = digits.reversed().toInt()
    @Volatile private var opened = -1L
    @Volatile private var listening = -1L
    private var voiced = 0
    private var lastSpeech = -1L
    private var captured = 0
    private var health: LiveCallHealth? = null
    var gap: LiveCallHealth.Gap? = null
        private set
    private var reply: ByteArray? = null
    @Volatile private var closed = false
    @Volatile var verified = false
        private set
    val accepted get() = opened >= 0
    val hasSpeech get() = listening >= 0
    fun transmitting(now: Long) = !closed && accepted && now - opened in 0 until SPEAK_MS

    // Consecutive windows of missing frames, not quiet PCM, justify retrying the transport.
    fun observe(session: Int, ready: Int, window: Int, now: Long, received: Boolean, sending: Boolean,
                lastDecoded: Long, micExpected: Boolean): Boolean {
        if (!transmitting(now) || gap != null || now - opened < 3000) return false
        val tracker = health ?: LiveCallHealth(session, ready, now).also { health = it }
        gap = tracker.report(session, ready, window, now, received, sending, false, lastDecoded, micExpected)
        return gap != null
    }

    @Synchronized fun accept(now: Long): Boolean {
        if (closed || accepted || now - created !in 0 until ACCEPT_MS) return false
        opened = now
        return true
    }

    /** Count only fresh decoded microphone PCM actually written to the SIM helper. */
    @Synchronized fun sent(pcm: ByteArray, now: Long) {
        if (!transmitting(now) || hasSpeech || PcmLevel.read(pcm).rms < 120) return
        if (now - lastSpeech > 450) voiced = 0
        lastSpeech = now
        voiced += pcm.size
        if (voiced >= 9 * AudioBridge.FRAME_BYTES) {
            listening = now
            reply = ByteArray(260 * AudioBridge.FRAME_BYTES)
        }
    }

    @Synchronized fun capture(pcm: ByteArray, now: Long): ByteArray? {
        val buffer = reply ?: return null
        if (!transmitting(now) || now < listening + 250) return null
        val count = minOf(pcm.size, buffer.size - captured)
        pcm.copyInto(buffer, captured, 0, count)
        captured += count
        if (captured < buffer.size) return null
        reply = null
        return buffer
    }

    @Synchronized fun resolve(pair: Int?, available: Boolean, now: Long): GuidedNumber.Answer {
        if (!transmitting(now) || !hasSpeech || reply != null) return GuidedNumber.Answer.IGNORED
        closed = true
        return when {
            !available -> GuidedNumber.Answer.UNAVAILABLE
            pair == null -> GuidedNumber.Answer.UNCLEAR
            pair != expected -> GuidedNumber.Answer.SPOKEN_WRONG
            else -> GuidedNumber.Answer.CORRECT.also { verified = true }
        }
    }

    @Synchronized fun discard() {
        closed = true
        reply?.fill(0)
        reply = null
    }

    companion object {
        const val ACCEPT_MS = 20_000L
        const val SPEAK_MS = 18_000L
        fun valid(value: String) = value.length == 2 && value.all { it in '1'..'9' } && value[0] != value[1]
        fun create(previous: Int, now: Long): PezhvakMic {
            val random = SecureRandom()
            while (true) {
                val value = (random.nextInt(89) + 10).toString()
                if (valid(value) && value.toInt() != previous && value.reversed().toInt() != previous)
                    return PezhvakMic(value, now)
            }
        }
    }
}
