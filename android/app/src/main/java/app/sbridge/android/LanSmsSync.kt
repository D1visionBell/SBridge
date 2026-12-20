package app.sbridge.android

import java.io.Closeable
import java.io.DataInputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.security.SecureRandom

/** One snapshot per BLE offer. The last (commit) frame stays on BLE. */
internal class LanSmsSync private constructor(
    private val selector: Selector,
    private val listeners: List<ServerSocketChannel>
) : Closeable {
    val endpoints = listeners.map { it.localAddress as InetSocketAddress }
    val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    @Volatile private var lastProgress = System.nanoTime()
    private var closed = false
    private var client: SocketChannel? = null

    fun stalled() = System.nanoTime() - lastProgress >= 12_000_000_000L

    fun send(frames: Sequence<ByteArray>): Boolean = runCatching {
        while (selector.isOpen) {
            selector.select()
            val ready = selector.selectedKeys().iterator()
            while (ready.hasNext()) {
                val listener = ready.next().channel() as ServerSocketChannel
                ready.remove()
                val socket = listener.accept() ?: continue
                socket.use {
                    if (!track(socket)) return false
                    try {
                        val session = Wire.smsLanSession(key)
                        if (!authenticate(socket, session)) return@use
                        val output = socket.socket().getOutputStream()
                        frames.forEach {
                            output.write(Wire.frame(session.seal(it)))
                            lastProgress = System.nanoTime()
                        }
                        return true
                    } finally {
                        track(null)
                    }
                }
            }
        }
        false
    }.getOrDefault(false)

    private fun authenticate(socket: SocketChannel, session: Wire.Session): Boolean = runCatching {
        socket.configureBlocking(true)
        val connection = socket.socket()
        connection.soTimeout = 800
        val input = DataInputStream(connection.getInputStream())
        require(input.readInt() == 25)
        val proof = ByteArray(25).also(input::readFully)
        session.open(proof).isEmpty()
    }.getOrDefault(false)

    @Synchronized
    private fun track(socket: SocketChannel?): Boolean {
        if (closed) return false
        client = socket
        return true
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { client?.close() }
        listeners.forEach { runCatching { it.close() } }
        runCatching { selector.close() }
    }

    companion object {
        const val CAPABILITY = "sms_lan_v1"

        fun listen(addresses: List<Inet4Address>): LanSmsSync? {
            val selector = runCatching { Selector.open() }.getOrNull() ?: return null
            val listeners = addresses.asSequence().distinct().mapNotNull { address ->
                val listener = runCatching { ServerSocketChannel.open() }.getOrNull() ?: return@mapNotNull null
                runCatching {
                    listener.bind(InetSocketAddress(address, 0), 4).configureBlocking(false)
                    listener.register(selector, java.nio.channels.SelectionKey.OP_ACCEPT)
                    listener
                }.getOrElse {
                    runCatching { listener.close() }
                    null
                }
            }.take(4).toList()
            if (listeners.isNotEmpty()) return LanSmsSync(selector, listeners)
            selector.close()
            return null
        }
    }
}
