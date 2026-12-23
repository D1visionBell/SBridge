package app.sbridge.android

import java.security.SecureRandom

/** Shared across route changes, discarded when this call ends. */
internal class GuidedCall {
    private val random = SecureRandom()
    @Volatile var introduced = false
    private var previous = -1
    private var voice: GuidedVoice? = null

    fun prompts(resources: android.content.res.Resources) =
        voice ?: GuidedVoice(resources).also { voice = it }

    @Synchronized fun next(bank: ByteArray, retry: ByteArray, now: Long): GuidedNumber {
        var pair = random.nextInt(100)
        while (pair == previous) pair = random.nextInt(100)
        previous = pair
        return GuidedNumber(bank, now, pair, this, retry)
    }
}

/** Input and confirmation run on the relay handler. Never log the digits or the reply. */
internal class GuidedNumber(private val bank: ByteArray, private val start: Long, private val code: Int,
                            private val call: GuidedCall = GuidedCall(), private val retry: ByteArray? = null) {
    enum class Answer { IGNORED, FIRST, PENDING, CORRECT, WRONG, SPOKEN_WRONG, UNCLEAR, UNAVAILABLE }
    private val intro = if (call.introduced) SHORT else INTRO
    private val frames = intro + DIGIT * 2
    private var speechMatched = false
    @Volatile var microphone: PezhvakMic? = null
        private set
    fun requestMicrophone(now: Long): PezhvakMic? {
        if (!answered || !speechMatched || keypadMatched != true || !playback || microphone != null) return null
        return PezhvakMic.create(code, now).also { microphone = it }
    }
    private var keypadMatched: Boolean? = null
    val checkingSpeech get() = keypadMatched != null && !answered && !speechMatched
    private var captured = 0
    private var reply: ByteArray? = ByteArray(260 * AudioBridge.FRAME_BYTES)

    // Called only under the stream lock. Transfer ownership once, for offline decoding.
    fun capture(pcm: ByteArray): ByteArray? {
        val dst = reply ?: return null
        val count = minOf(pcm.size, dst.size - captured)
        pcm.copyInto(dst, captured, 0, count)
        captured += count
        if (captured < dst.size) return null
        reply = null
        return dst
    }

    fun discard() {
        microphone?.discard()
        reply?.fill(0)
        reply = null
    }

    init {
        require(bank.size == BANK_BYTES && code in 0..99)
    }

    private val buffer = ByteArray(INPUT_BYTES)
    private var frame = 0
    @Volatile private var listenFrom = Long.MAX_VALUE
    private var first = -1
    private var answered = false
    var playback = false
        private set

    fun outgoing(now: Long): ByteArray {
        buffer.fill(0)
        if (now - start in SETTLE_MS until TIMEOUT_MS && frame < frames) {
            val source = if (frame < intro && intro == SHORT) checkNotNull(retry) else bank
            val index = when {
                frame < intro -> frame
                frame < intro + DIGIT -> INTRO + (code / 10) * DIGIT + frame - intro
                else -> INTRO + (code % 10) * DIGIT + frame - intro - DIGIT
            }
            source.copyInto(buffer, 0, index * INPUT_BYTES, (index + 1) * INPUT_BYTES)
            if (++frame == intro) call.introduced = true
            if (frame == frames) listenFrom = maxOf(now + GUARD_MS, start + SETTLE_MS + frames * 20L)
        }
        return buffer
    }

    // Pace the SIM track locally even if the Receiver is muted or loses microphone packets.
    // Rebase after a long scheduling pause instead of flooding the helper with late frames.
    fun playToSim(now: () -> Long, sleep: (Long) -> Unit, active: () -> Boolean,
                  feedback: () -> GuidedFeedback?, send: (ByteArray) -> Unit) {
        var due = now()
        while (active()) {
            val time = now()
            if (time < due) {
                sleep(due - time)
                continue
            }
            val clip = feedback()
            if (clip == null) {
                if (microphone != null) {
                    // The live microphone owns injection. Resume only for final feedback.
                    sleep(AudioBridge.FRAME_MS.toLong())
                    due = now()
                    continue
                }
                if (time - start >= TIMEOUT_MS) return
                send(outgoing(time))
            } else {
                if (!clip.play(buffer, true, time)) return
                send(buffer)
            }
            due = (if (time - due >= AudioBridge.FRAME_MS) time else due) + AudioBridge.FRAME_MS
        }
    }

    // Drop prompt sidetone and early speech. Later frames must come from the actual SIM.
    fun listening(now: Long) = now >= listenFrom && now - start < TIMEOUT_MS

    fun played(now: Long): Answer {
        if (answered || playback || !listening(now)) return Answer.IGNORED
        playback = true
        return resolve()
    }

    fun key(digit: Char, now: Long): Answer {
        if (answered || keypadMatched != null || !listening(now) || digit !in '0'..'9') return Answer.IGNORED
        if (first < 0) {
            first = digit - '0'
            return Answer.FIRST
        }
        keypadMatched = first * 10 + (digit - '0') == code
        return resolve()
    }

    fun spoken(pair: Int?, available: Boolean, now: Long): Answer {
        if (answered || speechMatched || !listening(now)) return Answer.IGNORED
        if (available && pair == code) {
            speechMatched = true
            return resolve()
        }
        answered = true
        return when {
            !available -> Answer.UNAVAILABLE
            pair == null -> Answer.UNCLEAR
            else -> Answer.SPOKEN_WRONG
        }
    }

    private fun resolve(): Answer {
        // The two digits may overtake the playback report. Never confirm before all three signals.
        if (!speechMatched || keypadMatched == null || (keypadMatched == true && !playback)) return Answer.PENDING
        answered = true
        return if (keypadMatched == true) Answer.CORRECT else Answer.WRONG
    }

    companion object {
        const val TIMEOUT_MS = 23_000L
        const val CALL_LIMIT_MS = 120_000L
        private const val SETTLE_MS = 900L
        private const val GUARD_MS = 300L
        // Benji, Persian. Decoded PCM16 mono at 48 kHz. Intro 4.8 s, then 0..9 at 800 ms each.
        private const val INPUT_BYTES = AudioBridge.FRAME_BYTES
        private const val INTRO = 240
        private const val DIGIT = 40
        private const val SHORT = 150
        const val RETRY_BYTES = SHORT * INPUT_BYTES
        const val BANK_BYTES = (INTRO + DIGIT * 10) * INPUT_BYTES
    }
}
