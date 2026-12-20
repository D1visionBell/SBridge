package app.sbridge.android

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LanControlTest {
    private val savedKey = ByteArray(32) { (it + 1).toByte() }
    private val otherKey = ByteArray(32) { (it + 101).toByte() }
    private val saved = listOf(ReceiverCredential("receiver", savedKey, legacy = false))

    @Test fun helloSelectsOnlyTheSavedPairingCredential() {
        val receiver = Wire.CentralHello()
        // One key tag (82 bytes) and two key tags (98 bytes) both select the saved pairing.
        val hello82 = Wire.receiverHello(receiver.request, listOf(savedKey))
        val hello98 = Wire.receiverHello(receiver.request, listOf(otherKey, savedKey))
        assertEquals(82, hello82.size)
        assertEquals(98, hello98.size)
        assertTrue(isLanHelloSize(hello82.size))
        assertTrue(isLanHelloSize(hello98.size))
        assertEquals("receiver", selectReceiverCredential(hello82, saved, null, false)?.id)
        assertEquals("receiver", selectReceiverCredential(hello98, saved, null, false)?.id)
        // An enrollment/QR ticket key is not a saved credential, so its hello never
        // selects anything over LAN; the 66-byte legacy hello is rejected by size.
        val ticketHello = Wire.receiverHello(Wire.CentralHello().request, listOf(otherKey))
        assertNull(selectReceiverCredential(ticketHello, saved, null, false))
        assertFalse(isLanHelloSize(66))
        assertFalse(isLanHelloSize(81))
        assertFalse(isLanHelloSize(99))
    }

    @Test fun helloReplyIs98BytesAndSealedReadyRoundTripsWithoutReplay() {
        val receiver = Wire.CentralHello()
        val hello = Wire.receiverHello(receiver.request, listOf(savedKey))
        val credential = checkNotNull(selectReceiverCredential(hello, saved, null, false))
        val (reply, senderSession) = Wire.makeHello(credential.key, hello.copyOf(66))
        assertEquals(98, reply.size)
        assertEquals(2.toByte(), reply[0])
        val receiverSession = receiver.accept(savedKey, reply)

        val ready = """{"type":"ready","lan_control_v1":"1","call_controls":"1"}"""
        val sealedReady = receiverSession.seal(ready.toByteArray())
        assertEquals(ready, Wire.decode(senderSession.open(sealedReady)))
        // A replayed sealed frame is rejected by the session counter, as on BLE.
        assertThrows(IllegalArgumentException::class.java) { senderSession.open(sealedReady) }

        val answer = """{"type":"ready"}"""
        assertEquals(answer, Wire.decode(receiverSession.open(senderSession.seal(answer.toByteArray()))))

        // Heartbeats are ordinary sealed JSON on the same session, in counter order.
        val ping = """{"type":"lan_ping"}"""
        assertEquals(ping, Wire.decode(senderSession.open(receiverSession.seal(ping.toByteArray()))))
        val pong = """{"type":"lan_pong"}"""
        assertEquals(pong, Wire.decode(receiverSession.open(senderSession.seal(pong.toByteArray()))))
    }

    @Test fun lanPromotionWaitsOutGraceUnlessACallIsUrgent() {
        // Idle BLE drop: LAN standby stays muted so a prompt BLE reconnect never
        // flaps control to Wi-Fi. Ringing/active call: promote at once.
        assertEquals(LAN_PROMOTE_GRACE_MS, lanPromotionDelayMs(callUrgent = false))
        assertTrue(LAN_PROMOTE_GRACE_MS > 0)
        assertEquals(0L, lanPromotionDelayMs(callUrgent = true))
    }

    @Test fun duplicateAnswerFromOwningReceiverIsNoOp() {
        // Resent after a BLE<->LAN switch: the first answer may have landed.
        for (state in listOf("active", "dialing", "held")) {
            assertTrue(state, duplicateAnswerIsNoOp(ownsCall = true, state = state))
        }
        // Still ringing is the real answer path; another receiver or an ended
        // call keeps the existing call_error behaviour.
        assertFalse(duplicateAnswerIsNoOp(ownsCall = true, state = "ringing"))
        assertFalse(duplicateAnswerIsNoOp(ownsCall = true, state = "ended"))
        assertFalse(duplicateAnswerIsNoOp(ownsCall = true, state = null))
        assertFalse(duplicateAnswerIsNoOp(ownsCall = false, state = "active"))
    }

    @Test fun readyRequiresExplicitLanControlCapability() {
        assertTrue(lanReadyAccepted("ready", "1"))
        assertFalse(lanReadyAccepted("ready", ""))
        assertFalse(lanReadyAccepted("ready", "0"))
        assertFalse(lanReadyAccepted("lan_ping", "1"))
    }

    @Test fun framedHelloReassemblesAcrossTcpReads() {
        val receiver = Wire.CentralHello()
        val hello = Wire.receiverHello(receiver.request, listOf(savedKey))
        val framed = Wire.frame(hello)
        val bodies = mutableListOf<ByteArray>()
        val reader = Wire.Reader()
        // Split inside the length header and inside the body, as TCP reads may.
        reader.feed(framed.copyOfRange(0, 2)) { bodies.add(it) }
        reader.feed(framed.copyOfRange(2, 40)) { bodies.add(it) }
        assertTrue(bodies.isEmpty())
        reader.feed(framed.copyOfRange(40, framed.size)) { bodies.add(it) }
        assertEquals(1, bodies.size)
        assertTrue(hello.contentEquals(bodies.single()))
    }

    @Test fun onlyLocalPeerAddressesAreAccepted() {
        for (local in listOf("127.0.0.1", "10.0.0.5", "172.16.3.4", "172.31.255.1",
            "192.168.1.20", "169.254.9.9", "::1", "fe80::1", "fd00::2", "fc12:3456::1")) {
            assertTrue(local, isLocalPeerAddress(InetAddress.getByName(local)))
        }
        for (routed in listOf("8.8.8.8", "172.32.0.1", "192.167.1.1", "100.64.0.1",
            "203.0.113.7", "2001:4860:4860::8888", "ff02::1")) {
            assertFalse(routed, isLocalPeerAddress(InetAddress.getByName(routed)))
        }
        assertFalse(isLocalPeerAddress(null))
    }
}
