package io.github.muntashirakon.adb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyStore;
import java.util.Base64;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

public class LocalPairingSocketTest {
    @Test
    public void closingSilentHandshakeReleasesTheWorkerForTheNextConnection() throws Exception {
        SSLContext tls = testTlsContext();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (LocalPairingSocket first = new LocalPairingSocket();
             ServerSocket silent = new ServerSocket(0, 1, loopback);
             SSLServerSocket healthy = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket(0, 1, loopback)) {
            silent.setSoTimeout(5_000);
            healthy.setSoTimeout(5_000);
            Future<?> blocked = worker.submit(() -> {
                try (SSLSocket ignored = first.openTls(silent.getLocalPort(), 30_000, tls.getSocketFactory())) {
                    return null;
                }
            });
            try (Socket peer = silent.accept()) {
                peer.setSoTimeout(5_000);
                assertEquals(22, peer.getInputStream().read()); // TLS ClientHello record
                first.close();

                Future<Integer> retried = worker.submit(() -> {
                    LocalPairingSocket second = new LocalPairingSocket();
                    try (SSLSocket client = second.openTls(healthy.getLocalPort(), 5_000, tls.getSocketFactory());
                         LocalPairingSocket raw = second) {
                        return client.getInputStream().read();
                    }
                });
                ExecutionException failure = assertThrows(ExecutionException.class, () -> blocked.get(5, TimeUnit.SECONDS));
                assertTrue(failure.getCause() instanceof IOException);
                try (SSLSocket responder = (SSLSocket) healthy.accept()) {
                    responder.setSoTimeout(5_000);
                    responder.getOutputStream().write(0x5a);
                    responder.getOutputStream().flush();
                }
                assertEquals(0x5a, retried.get(5, TimeUnit.SECONDS).intValue());
            }
        } finally {
            worker.shutdownNow();
        }
    }

    private static SSLContext testTlsContext() throws Exception {
        char[] password = "ezcall-test".toCharArray(); // password of the upstream test fixture keystore
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream fixture = LocalPairingSocketTest.class.getResourceAsStream("/pairing-loopback-test.base64")) {
            assertNotNull(fixture);
            keys.load(Base64.getMimeDecoder().wrap(fixture), password);
        }
        KeyManagerFactory keyManager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManager.init(keys, password);
        TrustManagerFactory trustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManager.init(keys);
        SSLContext tls = SSLContext.getInstance("TLSv1.3");
        tls.init(keyManager.getKeyManagers(), trustManager.getTrustManagers(), null);
        return tls;
    }
}
