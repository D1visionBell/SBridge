package app.sbridge.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * One authenticated control route to a receiver. [Peripheral] is the BLE route and
 * [LanControl] the LAN Wi-Fi route; RelayService picks a single active route per
 * receiver (BLE preferred) and only ever sends on that route.
 */
internal interface ControlChannel {
    fun links(): List<ReceiverLink>
    fun isCurrent(link: ReceiverLink): Boolean
    fun send(message: JSONObject): Boolean
    fun sendTo(id: String?, message: JSONObject): Boolean
    fun enqueue(id: String?, messages: List<JSONObject>, highPriority: Boolean = false,
                stillNeeded: (() -> Boolean)? = null): Boolean
    fun disconnectReceiver(id: String)
    fun sendForget(id: String, message: JSONObject): Boolean
    fun snapshotPaused(id: String): Boolean
    fun snapshotCapacity(id: String): Int
    fun clearBulk()
    fun callAudioActive(): Boolean
}

/** The receiver hello is 82 bytes (one key tag) or 98 bytes (two), exactly as on BLE. */
internal fun isLanHelloSize(size: Int) = size == 82 || size == 98

/** LAN ready must carry explicit capability flags; the compact BLE ready implies nothing. */
internal fun lanReadyAccepted(type: String, lanControlV1: String) =
    type == "ready" && lanControlV1 == "1"

/**
 * Hysteresis after an unexpected BLE drop: a muted LAN standby does not become the
 * active control route until this grace expires, so a BLE link that reconnects
 * promptly (the common frame-failure/supervision-timeout case) never flaps control
 * to Wi-Fi and back. A ringing/active/dialing call promotes immediately instead:
 * waiting out the grace could lose the ring or the answer/hangup that ends it.
 * Both sides run the same grace and either side can end it early with a
 * `lan_promote` frame on the standby session, so the two route choices converge
 * even when the phones notice the BLE drop seconds apart.
 */
internal const val LAN_PROMOTE_GRACE_MS = 20_000L

internal fun lanPromotionDelayMs(callUrgent: Boolean) = if (callUrgent) 0L else LAN_PROMOTE_GRACE_MS

/**
 * A `call_answer` resent after a transport switch (the first frame may have
 * been lost with the old route, or may have landed) is a no-op when this
 * receiver already owns the now-live call, never a `call_error` that would
 * end the receiver's CallKit presentation of a call it successfully answered.
 */
internal fun duplicateAnswerIsNoOp(ownsCall: Boolean, state: String?) =
    ownsCall && state in setOf("active", "dialing", "held")

/** Site-local, link-local, loopback, or IPv6 ULA peers only; never a routed address. */
internal fun isLocalPeerAddress(address: InetAddress?): Boolean {
    if (address == null) return false
    if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) return true
    val bytes = address.address
    if (bytes.size != 16) return false
    // IPv6 unique-local fc00::/7 (Java's isSiteLocalAddress only covers the deprecated fec0::/10).
    if ((bytes[0].toInt() and 0xFE) == 0xFC) return true
    // IPv4-mapped ::ffff:a.b.c.d presented as an IPv6 address.
    val mapped = (0 until 10).all { bytes[it] == 0.toByte() } &&
        bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
    if (!mapped) return false
    val a = bytes[12].toInt() and 0xFF
    val b = bytes[13].toInt() and 0xFF
    return a == 127 || a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
        (a == 169 && b == 254)
}

/**
 * LAN Wi-Fi control transport: the same sealed JSON control protocol as BLE, over TCP.
 *
 * Discovery is mDNS/DNS-SD `_sbridge._tcp` with TXT `v=1` only — no identity, names, or
 * numbers are advertised. The first frame is the receiver hello (82/98 bytes, exactly as
 * BLE); only a saved pairing credential is selected, so enrollment/QR tickets never work
 * over LAN and keys are never rotated here (`next` is always null). The receiver then
 * sends a sealed `ready` with explicit capability flags including `lan_control_v1=1`,
 * and Android replies with a sealed `{"type":"ready"}`. `lan_ping`/`lan_pong` heartbeats
 * are intercepted here and never reach RelayService.handleRequest.
 *
 * A LAN link may authenticate while BLE is up; RelayService keeps it as a muted standby
 * and promotes it only after the BLE link is gone and the promotion grace has expired
 * (or a call makes waiting unsafe). This class only owns sockets and
 * sessions — route selection lives in RelayService.
 */
internal class LanControl(
    context: Context,
    private val handler: Handler,
    private val selectSavedKey: (ByteArray) -> ReceiverCredential?,
    private val onReady: (ReceiverCredential, ReceiverLink, ByteArray?, String?) -> Boolean,
    private val onRequest: (ReceiverLink, JSONObject) -> Unit,
    private val onDisconnect: (ReceiverLink) -> Unit,
    private val onPromote: (ReceiverLink) -> Unit = {}
) : ControlChannel {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val peers = mutableSetOf<Peer>()
    @Volatile private var running = false
    private var server: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private sealed class Out {
        class Raw(val bytes: ByteArray) : Out()
        class Json(val bytes: ByteArray, val type: String, val highPriority: Boolean,
                   val stillNeeded: (() -> Boolean)?) : Out() {
            // Mirrors Peripheral.clearBulk: normal-queue frames and queued SMS are bulk.
            val bulk get() = !highPriority || type == "sms"
        }
    }

    private class Peer(val socket: Socket) {
        val input = Wire.Reader()
        val queue = LinkedBlockingQueue<Out>()
        val queuedBytes = AtomicInteger()
        val queueLock = Any()
        val closed = AtomicBoolean()
        val notified = AtomicBoolean()
        var setupDeadline: Runnable? = null
        @Volatile var session: Wire.Session? = null
        @Volatile var credential: ReceiverCredential? = null
        @Volatile var link: ReceiverLink? = null
        @Volatile var ready = false
        @Volatile var closing = false
        // Standby behind BLE: heartbeat only, queued control frames are dropped
        // by the writer instead of being delivered late from the muted route.
        @Volatile var muted = false
        @Volatile var lastInboundAt = SystemClock.elapsedRealtime()
        @Volatile var lastPingAt = lastInboundAt
    }

    /** Idempotent. Returns false when the listening socket cannot be opened; BLE is unaffected. */
    fun start(): Boolean {
        synchronized(lock) {
            if (running) return true
            val listener = runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(0), BACKLOG)
                }
            }.getOrNull() ?: return false
            server = listener
            running = true
            acquireMulticastLock()
            registerService(listener.localPort)
            thread(name = "sbridge-lan-accept", isDaemon = true) { acceptLoop(listener) }
            Log.i(TAG, "LAN control listening on port ${listener.localPort}")
            return true
        }
    }

    /** Idempotent. Ready links report through onDisconnect, like a dropped socket. */
    fun stop() {
        val current: List<Peer>
        synchronized(lock) {
            if (!running && server == null) return
            running = false
            runCatching { server?.close() }
            server = null
            unregisterService()
            releaseMulticastLock()
            current = peers.toList()
        }
        current.forEach(::closePeer)
    }

    private fun acceptLoop(listener: ServerSocket) {
        while (running) {
            val socket = try {
                listener.accept()
            } catch (_: Exception) {
                if (!running) break
                Log.w(TAG, "LAN control accept failed; retrying")
                runCatching { Thread.sleep(ACCEPT_RETRY_MS) }
                continue
            }
            if (!running || !isLocalPeerAddress(socket.inetAddress)) {
                runCatching { socket.close() }
                continue
            }
            val peer = Peer(socket)
            val admitted = synchronized(lock) {
                val unauthenticated = peers.count { !it.ready }
                if (!running || unauthenticated >= MAX_UNAUTHENTICATED ||
                    peers.size >= PairedReceivers.LIMIT + MAX_UNAUTHENTICATED) false
                else {
                    peers.add(peer)
                    true
                }
            }
            if (!admitted) {
                runCatching { socket.close() }
                continue
            }
            runCatching {
                socket.tcpNoDelay = true
                socket.keepAlive = true
            }
            peer.setupDeadline = Runnable { if (!peer.ready) closePeer(peer) }
            peer.setupDeadline?.let { handler.postDelayed(it, HELLO_TIMEOUT_MS) }
            thread(name = "sbridge-lan-write", isDaemon = true) { writeLoop(peer) }
            thread(name = "sbridge-lan-read", isDaemon = true) { readLoop(peer) }
        }
    }

    private fun readLoop(peer: Peer) {
        try {
            val input = peer.socket.getInputStream()
            val buffer = ByteArray(READ_BUFFER_BYTES)
            while (!peer.closed.get()) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                peer.input.feed(buffer.copyOf(count)) { body -> receiveFrame(peer, body) }
            }
        } catch (_: Exception) {
            // A malformed frame, failed hello, or dropped socket all end this connection only.
        } finally {
            closePeer(peer)
        }
    }

    private fun receiveFrame(peer: Peer, body: ByteArray) {
        peer.lastInboundAt = SystemClock.elapsedRealtime()
        val session = peer.session
        if (session == null) {
            // Saved pairings only: no 66-byte legacy hello and no enrollment ticket over LAN.
            require(isLanHelloSize(body.size))
            val credential = requireNotNull(selectSavedKey(body))
            peer.credential = credential
            val (reply, derived) = Wire.makeHello(credential.key, body.copyOf(66))
            peer.session = derived
            enqueueRaw(peer, Wire.frame(reply))
            return
        }
        val message = JSONObject(Wire.decode(session.open(body)))
        if (!peer.ready) {
            require(lanReadyAccepted(message.optString("type"), message.optString(CAPABILITY)))
            // RelayService state lives on the handler; hold the reader so no request can
            // overtake authentication, exactly as BLE serializes frames on the handler.
            val latch = CountDownLatch(1)
            var failure: Exception? = null
            handler.post {
                try {
                    processReady(peer, message)
                } catch (error: Exception) {
                    failure = error
                } finally {
                    latch.countDown()
                }
            }
            check(latch.await(HELLO_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            failure?.let { throw it }
            return
        }
        when (message.optString("type")) {
            PING -> enqueueJson(peer, JSONObject().put("type", PONG).apply {
                (message.opt("id") as? String)?.let { put("id", it) }
            }, highPriority = true, force = true)
            PONG -> Unit
            // The receiver ended the promotion grace early (its timer expired, or a
            // call made waiting unsafe). Intercepted here, like heartbeats, so it
            // works while this link is still a muted standby in RelayService.
            PROMOTE -> peer.link?.let { link -> handler.post { onPromote(link) } }
            else -> peer.link?.let { link -> handler.post { onRequest(link, message) } }
        }
    }

    // Handler thread only.
    private fun processReady(peer: Peer, message: JSONObject) {
        check(!peer.closed.get())
        val credential = checkNotNull(peer.credential)
        // A reconnecting receiver replaces its previous LAN socket instead of waiting for
        // the heartbeat timeout to notice the old one is dead. The credential is the proof.
        synchronized(lock) {
            peers.filter { it !== peer && it.ready && it.link?.id == credential.id }
        }.forEach(::closePeer)
        // Explicit capability flags only; the compact BLE ready (rc=1) implies nothing here.
        fun flag(name: String) = message.optString(name) == "1"
        val audioRouteV2 = flag("audio_route_v2")
        val lanAudio = flag("lan_audio")
        val supportsPinnedMedia = flag(BleAudioChannel.CAPABILITY) || flag("audio_coc_v1")
        val link = ReceiverLink(credential.id, supportsPingReply = flag("ping_reply"),
            supportsSmsTombstones = flag("sms_tombstones"),
            supportsSmsLan = flag(LanSmsSync.CAPABILITY),
            supportsCalibration = audioRouteV2 && flag("audio_calibration"),
            supportsEndReceipt = flag("call_end_ack"),
            persistentCall = flag("persistent_call"),
            diagnosticRole = (message.opt("diagnostics") as? String)
                ?.takeIf { it == "android_receiver" || it == "iphone_receiver" },
            supportsLanHotspot = flag(LocalHotspotProtocol.CAPABILITY),
            transport = LinkTransport.LAN)
        link.callControls = flag("call_controls")
        link.callProgress = flag("call_progress")
        link.callOwnership = flag("call_ownership")
        link.audioRouteV2 = audioRouteV2
        link.audioPairs = flag("audio_pairs")
        link.lanPcm = flag(LanPcm.CAPABILITY)
        link.libOpusDownlink = message.optString(SbridgeOpus.CAPABILITY) == "1"
        link.lanAudio = lanAudio
        link.mediaPinned = supportsPinnedMedia
        link.lanAudioRefresh = message.optString(LanAudio.REFRESH_CAPABILITY) == "1"
        link.lanAudioPrepare = flag(LanAudio.PREPARE_CAPABILITY) && lanAudio && audioRouteV2 && supportsPinnedMedia
        link.lanAudioDialPrepare = flag(LanAudio.DIAL_PREPARE_CAPABILITY) && link.lanAudioPrepare
        link.lanAudioKeep = flag(LanAudio.KEEP_CAPABILITY) && lanAudio && audioRouteV2 &&
            supportsPinnedMedia && link.persistentCall
        link.canForget = flag("unpair")
        link.supportsLanPromote = flag(PROMOTE_CAPABILITY)
        val receiverName = bluetoothPeerLabel(message.opt("device_name") as? String)
        // LAN never rotates keys: next is null even when the receiver asks to rekey.
        val accepted = try {
            onReady(credential, link, null, receiverName)
        } finally {
            credential.key.fill(0)
            peer.credential = null
        }
        require(accepted)
        peer.link = link
        peer.ready = true
        peer.setupDeadline?.let { handler.removeCallbacks(it) }
        check(enqueueJson(peer, JSONObject().put("type", "ready"), highPriority = true))
        Log.i(TAG, "LAN control link authenticated")
    }

    // The single writer thread is the only place frames are sealed, so session counters
    // stay in queue order no matter which thread enqueued a message.
    private fun writeLoop(peer: Peer) {
        try {
            val output: OutputStream = peer.socket.getOutputStream()
            while (!peer.closed.get()) {
                val item = peer.queue.poll(HEARTBEAT_TICK_MS, TimeUnit.MILLISECONDS)
                val now = SystemClock.elapsedRealtime()
                if (peer.ready && now - peer.lastInboundAt > HEARTBEAT_TIMEOUT_MS) break
                if (peer.ready && !peer.closing && now - peer.lastPingAt >= PING_INTERVAL_MS) {
                    peer.lastPingAt = now
                    enqueueJson(peer, JSONObject().put("type", PING), highPriority = true, force = true)
                }
                if (item == null) continue
                when (item) {
                    is Out.Raw -> output.write(item.bytes)
                    is Out.Json -> {
                        peer.queuedBytes.addAndGet(-item.bytes.size)
                        if (peer.muted && item.type !in MUTED_ALLOWED) continue
                        if (!stillNeeded(item)) continue
                        val session = peer.session ?: continue
                        output.write(Wire.frame(session.seal(item.bytes)))
                    }
                }
                output.flush()
            }
        } catch (_: Exception) {
            // The reader side reports the disconnect; a failed write just ends the socket.
        } finally {
            closePeer(peer)
        }
    }

    // stillNeeded reads RelayService state, which lives on the handler thread;
    // sealing itself stays on this writer thread.
    private fun stillNeeded(item: Out.Json): Boolean {
        val check = item.stillNeeded ?: return true
        val latch = CountDownLatch(1)
        var needed = false
        handler.post {
            needed = runCatching { check() }.getOrDefault(false)
            latch.countDown()
        }
        return latch.await(STILL_NEEDED_TIMEOUT_MS, TimeUnit.MILLISECONDS) && needed
    }

    private fun closePeer(peer: Peer) {
        if (!peer.closed.compareAndSet(false, true)) return
        synchronized(lock) { peers.remove(peer) }
        peer.setupDeadline?.let { handler.removeCallbacks(it) }
        peer.credential?.key?.fill(0)
        peer.credential = null
        runCatching { peer.socket.close() }
        val link = peer.link
        if (link != null && peer.ready && peer.notified.compareAndSet(false, true)) {
            handler.post { onDisconnect(link) }
        }
    }

    override fun links(): List<ReceiverLink> = synchronized(lock) {
        peers.mapNotNull { it.link?.takeIf { _ -> it.ready && !it.closing && !it.closed.get() } }
    }

    override fun isCurrent(link: ReceiverLink) = link in links()

    private fun readyPeer(id: String?) = synchronized(lock) {
        peers.firstOrNull { it.ready && !it.closing && !it.closed.get() && it.link?.id == id }
    }

    override fun send(message: JSONObject): Boolean = links().map { sendTo(it.id, message) }.any { it }

    override fun sendTo(id: String?, message: JSONObject): Boolean =
        enqueue(id, listOf(message), highPriority = true)

    override fun enqueue(id: String?, messages: List<JSONObject>, highPriority: Boolean,
                         stillNeeded: (() -> Boolean)?): Boolean {
        val peer = readyPeer(id) ?: return false
        val encoded = messages.map { message ->
            Out.Json(message.toString().toByteArray(), message.optString("type"), highPriority, stillNeeded)
        }
        if (encoded.any { it.bytes.size > Wire.MAX_FRAME - 25 }) return false
        val bytes = encoded.sumOf { it.bytes.size }
        val queueLimit = if (highPriority) MAX_QUEUE else MAX_QUEUE - Wire.MAX_FRAME
        synchronized(peer.queueLock) {
            if (peer.closed.get() || peer.closing || peer.muted ||
                peer.queuedBytes.get() + bytes > queueLimit) return false
            peer.queuedBytes.addAndGet(bytes)
            encoded.forEach(peer.queue::offer)
        }
        return !peer.closed.get()
    }

    private fun enqueueJson(peer: Peer, message: JSONObject, highPriority: Boolean,
                            force: Boolean = false): Boolean {
        val item = Out.Json(message.toString().toByteArray(), message.optString("type"), highPriority, null)
        synchronized(peer.queueLock) {
            if (peer.closed.get() || (peer.closing && !force)) return false
            peer.queuedBytes.addAndGet(item.bytes.size)
            peer.queue.offer(item)
        }
        return true
    }

    private fun enqueueRaw(peer: Peer, bytes: ByteArray) {
        synchronized(peer.queueLock) {
            if (!peer.closed.get()) peer.queue.offer(Out.Raw(bytes))
        }
    }

    override fun disconnectReceiver(id: String) {
        synchronized(lock) {
            peers.filter { (it.link?.id ?: it.credential?.id) == id }
        }.forEach(::closePeer)
    }

    override fun sendForget(id: String, message: JSONObject): Boolean {
        val peer = readyPeer(id)?.takeIf { it.link?.canForget == true } ?: return false
        peer.closing = true
        clearQueued(peer) { true }
        // The unpair frame is the last control frame on this socket; RelayService closes
        // the link on unpair_ack or after its timeout, as on BLE.
        return enqueueJson(peer, message, highPriority = true, force = true)
    }

    /** Mutes/unmutes a receiver's LAN route as RelayService moves it between standby and active. */
    fun setMuted(id: String, muted: Boolean) {
        synchronized(lock) {
            peers.filter { (it.link?.id ?: it.credential?.id) == id }
        }.forEach { it.muted = muted }
    }

    /** Drops queued control frames when this route is demoted to standby: never replayed. */
    fun clearQueued(id: String) {
        val peer = synchronized(lock) { peers.firstOrNull { it.link?.id == id } } ?: return
        clearQueued(peer) { it.type != PING && it.type != PONG }
    }

    override fun clearBulk() {
        synchronized(lock) { peers.toList() }.forEach { peer -> clearQueued(peer) { it.bulk } }
    }

    private fun clearQueued(peer: Peer, drop: (Out.Json) -> Boolean) {
        synchronized(peer.queueLock) {
            val kept = peer.queue.filter { item -> item !is Out.Json || !drop(item) }
            if (kept.size == peer.queue.size) return
            peer.queue.clear()
            peer.queue.addAll(kept)
            peer.queuedBytes.set(kept.sumOf { if (it is Out.Json) it.bytes.size else 0 })
        }
    }

    // TCP has no shared indication slot to yield to call audio; RelayService pauses
    // snapshot enqueue itself while a call is up on the LAN route.
    override fun snapshotPaused(id: String) = false

    override fun snapshotCapacity(id: String) = SNAPSHOT_CAPACITY

    override fun callAudioActive() = false

    private fun registerService(port: Int) {
        val nsd = appContext.getSystemService(NsdManager::class.java) ?: return
        val info = NsdServiceInfo().apply {
            serviceName = SERVICE_NAME
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("v", "1")
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.i(TAG, "LAN control advertised as ${info.serviceType}")
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "LAN control advertisement failed: $errorCode")
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        registration = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { Log.w(TAG, "LAN control advertisement unavailable: ${it.javaClass.simpleName}") }
    }

    private fun unregisterService() {
        val listener = registration ?: return
        registration = null
        runCatching {
            appContext.getSystemService(NsdManager::class.java)?.unregisterService(listener)
        }
    }

    private fun acquireMulticastLock() {
        // Held only while advertising, so mDNS stays reachable on Wi-Fi drivers that
        // otherwise filter multicast while the screen is off.
        multicastLock = runCatching {
            appContext.getSystemService(WifiManager::class.java)
                ?.createMulticastLock("sbridge-lan-control")
                ?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }.getOrNull()
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        multicastLock = null
    }

    companion object {
        const val SERVICE_TYPE = "_sbridge._tcp"
        const val CAPABILITY = "lan_control_v1"
        const val PING = "lan_ping"
        const val PONG = "lan_pong"
        const val PROMOTE = "lan_promote"
        // Explicit in both ready forms, never compact-implied: an older receiver
        // promotes LAN the instant BLE drops, so grace is only safe when the peer
        // advertises that it also waits and understands the promote frame.
        const val PROMOTE_CAPABILITY = "lan_promote_v1"
        private const val SERVICE_NAME = "SBridge"
        private const val TAG = "SBridgeRelay"
        private const val BACKLOG = 8
        private const val MAX_UNAUTHENTICATED = 3
        private const val HELLO_TIMEOUT_MS = 20_000L
        private const val PING_INTERVAL_MS = 15_000L
        private const val HEARTBEAT_TIMEOUT_MS = 45_000L
        private const val HEARTBEAT_TICK_MS = 1_000L
        private const val READ_BUFFER_BYTES = 16_384
        private const val ACCEPT_RETRY_MS = 1_000L
        private const val STILL_NEEDED_TIMEOUT_MS = 5_000L
        private val MUTED_ALLOWED = setOf(PING, PONG, PROMOTE, "ready", "unpair")
        private const val MAX_QUEUE = 5 * 1024 * 1024
        private const val SNAPSHOT_CAPACITY = 12_000
        private const val PREFS = "lan_control"
        private const val PREF_ENABLED = "enabled"

        fun enabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_ENABLED, true)

        fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_ENABLED, enabled).apply()
        }
    }
}
