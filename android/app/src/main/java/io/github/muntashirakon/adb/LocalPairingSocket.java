package io.github.muntashirakon.adb;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Holds the underlying socket so cancellation can interrupt both TLS and pairing reads. */
public final class LocalPairingSocket implements Closeable {
    private static final String LOOPBACK = "127.0.0.1";
    private final Socket socket = new Socket();

    SSLSocket openTls(int port, int timeoutMs, SSLSocketFactory factory) throws IOException {
        SSLSocket tls = null;
        try {
            socket.connect(new InetSocketAddress(LOOPBACK, port), timeoutMs);
            socket.setTcpNoDelay(true);
            tls = (SSLSocket) factory.createSocket(socket, LOOPBACK, port, true);
            tls.setSoTimeout(timeoutMs);
            tls.startHandshake();
            return tls;
        } catch (IOException | RuntimeException error) {
            // Close the raw socket first so cleanup cannot wait for the TLS peer.
            try (SSLSocket failedTls = tls; Socket failedSocket = socket) {
                throw error;
            }
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
