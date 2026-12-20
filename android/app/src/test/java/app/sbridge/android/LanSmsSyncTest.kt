package app.sbridge.android

import java.io.DataInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

class LanSmsSyncTest {
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address
    private val fixture = listOf(
        """{"type":"sync_begin","id":"fixture"}""",
        """{"type":"sms_batch","id":"fixture","items":[{"row":21,"body":"synthetic SMS"}]}""",
        """{"type":"sms_unread_batch","id":"fixture","rows":[21]}""",
        """{"type":"sms_deleted_batch","id":"fixture","ids":["synthetic-tombstone"]}"""
    )

    @Test fun packetVectorsMatchSwiftAndRejectReplay() {
        val key = ByteArray(32) { it.toByte() }
        val phone = Wire.smsLanSession(key, central = true)
        val sender = Wire.smsLanSession(key)
        val proof = phone.seal(byteArrayOf())
        assertArrayEquals(hex("030000000000000000e719baa724504ea770569117be3e6a42"), proof)
        assertArrayEquals(byteArrayOf(), sender.open(proof))
        assertThrows(IllegalArgumentException::class.java) { sender.open(proof) }
        val message = "synthetic SMS".toByteArray()
        val sealed = sender.seal(message)
        assertArrayEquals(hex("0300000000000000002b6d52ef7c0aad79ea1a7efe1992dd68545034a02f81dcdbd38820036f"), sealed)
        val tampered = sealed.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        assertThrows(AEADBadTagException::class.java) { phone.open(tampered) }
        assertArrayEquals(message, phone.open(sealed))
    }

    @Test fun authenticatedTcpStreamsTheExistingBatchesInOrder() {
        checkNotNull(LanSmsSync.listen(listOf(loopback))).use { lan ->
            val sent = send(lan, fixture.asSequence())
            connect(lan, Wire.smsLanSession(ByteArray(32), central = true)).use { socket ->
                assertEquals(-1, socket.getInputStream().read())
            }
            val link = Wire.smsLanSession(lan.key, central = true)
            connect(lan, link).use { socket ->
                val input = DataInputStream(socket.getInputStream())
                assertEquals(fixture, List(fixture.size) { read(input, link) })
                assertEquals(-1, input.read())
            }
            assertTrue(sent.get(3, SECONDS))
        }
    }

    @Test fun losingTcpAfterAnSmsBatchStopsTheSnapshotStream() {
        checkNotNull(LanSmsSync.listen(listOf(loopback))).use { lan ->
            val resume = CountDownLatch(1)
            val sent = send(lan, sequence {
                yield(fixture[0])
                yield(fixture[1])
                check(resume.await(3, SECONDS))
                yieldAll(fixture.drop(2))
            })
            try {
                val link = Wire.smsLanSession(lan.key, central = true)
                connect(lan, link).use { socket ->
                    val input = DataInputStream(socket.getInputStream())
                    assertEquals(fixture.take(2), List(2) { read(input, link) })
                    lan.close()
                    assertEquals(-1, input.read())
                }
            } finally {
                resume.countDown()
            }
            assertFalse(sent.get(3, SECONDS))
        }
    }

    private fun send(lan: LanSmsSync, frames: Sequence<String>) =
        FutureTask { lan.send(frames.map { it.toByteArray() }) }.also { thread(isDaemon = true) { it.run() } }

    private fun connect(lan: LanSmsSync, link: Wire.Session) = Socket().apply {
        soTimeout = 3_000
        connect(lan.endpoints.single(), 3_000)
        getOutputStream().write(Wire.frame(link.seal(byteArrayOf())))
    }

    private fun read(input: DataInputStream, link: Wire.Session): String =
        Wire.decode(link.open(ByteArray(input.readInt()).also(input::readFully)))

    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
