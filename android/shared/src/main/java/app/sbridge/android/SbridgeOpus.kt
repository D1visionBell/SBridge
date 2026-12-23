package app.sbridge.android

internal class SbridgeOpus(packetLimit: Int) : Opus.CallEncoder {
    private var state = open(Opus.bitRate(packetLimit))
    private val packet = ByteArray(packetLimit)
    private var fallback: Opus.CallEncoder? = null

    init {
        check(state != 0L)
    }

    override fun encode(pcm: ByteArray): List<ByteArray> {
        require(pcm.size == Opus.FRAME_BYTES)
        fallback?.let { return it.encode(pcm) }
        check(state != 0L)
        val count = encodeFrame(state, pcm, packet)
        if (count > 0) return listOf(packet.copyOf(count))
        // A native encode error should not silence the rest of the call.
        val system = runCatching { Opus.Encoder(packet.size) }.getOrNull() ?: return emptyList()
        fallback = system
        close(state)
        state = 0L
        return system.encode(pcm)
    }

    override fun release() {
        fallback?.release()
        fallback = null
        if (state == 0L) return
        close(state)
        state = 0L
    }

    private external fun open(bitrate: Int): Long
    private external fun encodeFrame(state: Long, pcm: ByteArray, packet: ByteArray): Int
    private external fun close(state: Long)

    class Decoder private constructor() : Opus.CallDecoder {
        private val state = open().also { check(it != 0L) }

        override fun decode(packet: ByteArray, outputWaitUs: Long): ByteArray? {
            val pcm = ByteArray(Opus.FRAME_BYTES)
            return pcm.takeIf { decodeFrame(state, packet, it) }
        }

        override fun decodeInto(packet: ByteArray, output: ByteArray, fec: Boolean, outputWaitUs: Long): Boolean {
            if (output.size != Opus.FRAME_BYTES) return false
            return if (fec) fecFrame(packet, output) else decodeFrame(state, packet, output)
        }

        override fun conceal(): ByteArray? {
            val pcm = ByteArray(Opus.FRAME_BYTES)
            return pcm.takeIf { concealInto(it) }
        }

        override fun concealInto(output: ByteArray): Boolean =
            output.size == Opus.FRAME_BYTES &&
                // SBridge: libsbridgeopus.so may predate these symbols; never let a
                // missing native method crash gap concealment.
                runCatching { concealFrame(state, output) }.getOrDefault(false)

        override fun recover(packet: ByteArray): ByteArray? {
            val pcm = ByteArray(Opus.FRAME_BYTES)
            return pcm.takeIf { fecFrame(packet, it) }
        }

        private fun fecFrame(packet: ByteArray, output: ByteArray): Boolean =
            runCatching { decodeFecFrame(state, packet, output) }.getOrDefault(false)

        override fun release() = close(state)

        private external fun open(): Long
        private external fun decodeFrame(state: Long, packet: ByteArray, pcm: ByteArray): Boolean
        private external fun decodeFecFrame(state: Long, packet: ByteArray, pcm: ByteArray): Boolean
        private external fun concealFrame(state: Long, pcm: ByteArray): Boolean
        private external fun close(state: Long)

        companion object {
            fun openOrNull(): Decoder? = if (available) runCatching { Decoder() }.getOrNull() else null
        }
    }

    companion object {
        const val CAPABILITY = "libopus_downlink"

        fun openEncoderOrNull(packetLimit: Int): Opus.CallEncoder? =
            if (available && packetLimit in 1..1275) runCatching { SbridgeOpus(packetLimit) }.getOrNull() else null

        fun preferred(media: CallMedia, receiverSupportsLibOpus: Boolean, guided: Boolean) =
            media == CallMedia.COC && receiverSupportsLibOpus && !guided

        fun acceptsDownlink(media: CallMedia?, offered: Boolean, paired: Boolean) =
            media == CallMedia.COC && offered && !paired

        val available by lazy {
            try {
                System.loadLibrary("sbridgeopus")
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }
}
