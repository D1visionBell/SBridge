package app.sbridge.receiver

/** Reset on every new activation. Capture for readiness stays local until a valid prompt follows consent. */
internal sealed class PezhvakTurn {
    object Invite : PezhvakTurn()
    object Pending : PezhvakTurn()
    class Speak(val digits: String, val startedAt: Long) : PezhvakTurn()

    fun permitsAudio(capturedAt: Long) = this is Speak && capturedAt - startedAt in 0 until 18_000L

    fun prompt(digits: String, now: Long): PezhvakTurn {
        if (this !== Pending || digits.length != 2 || digits.any { it !in '1'..'9' } || digits[0] == digits[1])
            return this
        return Speak(digits, now)
    }
}
