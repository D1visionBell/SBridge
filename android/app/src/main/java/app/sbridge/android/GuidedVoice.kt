package app.sbridge.android

import android.content.res.Resources
import java.io.DataInputStream
import java.io.InputStream

/** Decode once on the call control worker. No disk cache or codec calls on live audio threads. */
internal class GuidedVoice(private val resources: Resources) {
    private fun read(id: Int) = resources.openRawResource(id).use { stream ->
        decode(stream, checkNotNull(SbridgeOpus.Decoder.openOrNull()))
    }

    val digits = read(R.raw.benji_digits).also { require(it.size == GuidedNumber.BANK_BYTES) }
    val retry = read(R.raw.benji_retry).also { require(it.size == GuidedNumber.RETRY_BYTES) }
    val success = read(R.raw.benji_success)
    val wrong = read(R.raw.benji_wrong)
    val unclear = read(R.raw.benji_unclear)

    companion object {
        // See tools/pack_guided_audio.py. Big-endian uint16 count, pre-skip and packet lengths.
        fun decode(input: InputStream, decoder: Opus.CallDecoder): ByteArray = try {
            val stream = DataInputStream(input.buffered())
            val count = stream.readUnsignedShort()
            val skip = stream.readUnsignedShort() * 2
            val frame = AudioBridge.FRAME_BYTES
            require(count in 1..640 && skip in 1 until frame)
            val pcm = ByteArray(count * frame)
            repeat(count + 1) { index ->
                val length = stream.readUnsignedShort()
                require(length in 1..1275)
                val packet = ByteArray(length).also { stream.readFully(it) }
                val decoded = checkNotNull(decoder.decode(packet))
                require(decoded.size == frame)
                val offset = index * frame - skip
                decoded.copyInto(pcm, maxOf(offset, 0), maxOf(-offset, 0), minOf(frame, pcm.size - offset))
            }
            require(stream.read() == -1)
            pcm
        } finally {
            decoder.release()
        }
    }
}
