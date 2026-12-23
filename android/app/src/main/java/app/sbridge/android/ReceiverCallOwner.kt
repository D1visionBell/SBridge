package app.sbridge.android

internal class ReceiverCredential(val id: String, val key: ByteArray, val legacy: Boolean)

internal enum class LinkTransport { BLE, LAN }

// With a modern (non-legacy) pairing the LAN Wi-Fi route can carry the link while
// Bluetooth is off, so Bluetooth is only strictly needed for enrollment or legacy pairings.
internal fun needsBluetoothForLink(enrolling: Boolean, credentials: List<ReceiverCredential>) =
    enrolling || credentials.none { !it.legacy }

internal class ReceiverLink(val id: String, val supportsPingReply: Boolean = false, val supportsSmsTombstones: Boolean = false,
                            val supportsSmsLan: Boolean = false, val supportsCalibration: Boolean = false,
                            val supportsEndReceipt: Boolean = false, val diagnosticRole: String? = null,
                            val persistentCall: Boolean = false, val supportsLanHotspot: Boolean = false,
                            val transport: LinkTransport = LinkTransport.BLE) {
    var supportsAudioRetry = false
    var supportsPezhvak = false
    // Repeated requests on this exact authenticated link must not restart audio again.
    private var resumed: String? = null
    private var resumedAt = 0L
    private var retainedAudio = false
    fun acknowledgedResume(id: String, audio: Boolean, now: Long) {
        resumed = id
        retainedAudio = audio
        resumedAt = now
    }

    fun resumeReply(id: String, now: Long): Boolean? =
        retainedAudio.takeIf { resumed == id && now - resumedAt in 0L..12_000L }
    var cocRetryAfter = 0L
    // Effective ready-message capabilities, set by whichever transport authenticated
    // this link so RelayService gates behave the same on BLE and LAN routes.
    // lanAudioPrepare/lanAudioDialPrepare/lanAudioKeep already include their
    // lan_audio + audio_route_v2 + pinned-media (and persistent-call) prerequisites.
    var callControls = false
    var callProgress = false
    var callOwnership = false
    var audioRouteV2 = false
    var audioPairs = false
    var lanPcm = false
    var libOpusDownlink = false
    var lanAudio = false
    var mediaPinned = false
    var lanAudioRefresh = false
    var lanAudioPrepare = false
    var lanAudioDialPrepare = false
    var lanAudioKeep = false
    var canForget = false
    // Receiver waits out the LAN promotion grace and understands lan_promote.
    var supportsLanPromote = false

    fun audioStateType(retrying: Boolean): String? =
        if (!retrying) "audio_stop" else "audio_retry".takeIf { supportsAudioRetry }
}

internal fun connectionTestTarget(links: List<ReceiverLink>, receiverId: String) =
    links.firstOrNull { it.id == receiverId && it.supportsPingReply }

internal fun selectReceiverCredential(request: ByteArray, saved: List<ReceiverCredential>,
                                      enrollment: ReceiverCredential?, legacyReserved: Boolean): ReceiverCredential? {
    val credential = when (request.size) {
        66 -> saved.firstOrNull { it.legacy } ?: enrollment?.takeUnless { legacyReserved }
            ?.let { ReceiverCredential(it.id, it.key, legacy = true) }
        82, 98 -> (saved + listOfNotNull(enrollment)).singleOrNull { Wire.matchesReceiverHello(it.key, request) }
        else -> null
    }
    return credential?.let { ReceiverCredential(it.id, it.key.copyOf(), it.legacy) }
}

/** Mutated on the relay handler. The receiver ID survives transport reconnects and key rotation. */
internal class ReceiverCallOwner {
    data class Claim(val call: String, val receiver: String)
    var claim: Claim? = null
        private set

    fun owns(call: String, receiver: String) = claim == Claim(call, receiver)

    fun acquire(call: String, receiver: String): Boolean {
        if (claim == null) claim = Claim(call, receiver)
        return owns(call, receiver)
    }

    fun release(call: String) {
        if (claim?.call == call) claim = null
    }
}
