package app.sbridge.android

/** Device-to-device telephony patches, distinct from Android's stream mute flags. */
internal enum class DirectCallPaths(val wire: Byte) {
    UNKNOWN(0), BOTH(1), PLAYBACK(2), MICROPHONE(3), NONE(4);

    enum class Port { RX, TX, DEVICE, MIX }
    data class Patch(val sources: List<Port>, val sinks: List<Port>)

    fun confirmedBy(later: DirectCallPaths) = if (this == later) this else UNKNOWN

    companion object {
        fun decode(value: Byte) = entries.firstOrNull { it.wire == value } ?: UNKNOWN

        fun inspect(patches: List<Patch>): DirectCallPaths {
            var playback = false
            var microphone = false
            var capture = false
            var injection = false
            for ((sources, sinks) in patches) {
                if (sources.isEmpty() || sinks.isEmpty() || Port.TX in sources || Port.RX in sinks) return UNKNOWN
                if (Port.RX in sources) {
                    if (Port.TX in sinks) return UNKNOWN
                    if (Port.DEVICE in sinks) playback = true
                    if (Port.MIX in sinks) capture = true
                }
                if (Port.TX in sinks) {
                    if (Port.DEVICE in sources) microphone = true
                    if (Port.MIX in sources) injection = true
                }
            }
            // A filtered or incomplete graph must never win merely because it omitted the phone.
            return when {
                playback && microphone -> BOTH
                playback -> PLAYBACK
                microphone -> MICROPHONE
                capture && injection -> NONE
                else -> UNKNOWN
            }
        }
    }
}
