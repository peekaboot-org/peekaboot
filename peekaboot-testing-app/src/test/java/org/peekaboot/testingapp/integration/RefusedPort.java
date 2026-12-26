package org.peekaboot.testingapp.integration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** A loopback port that is held and never listening, so it stays ours and every connection to it is refused. */
public final class RefusedPort implements AutoCloseable {

    private final Socket held = new Socket();
    private final Socket peer;

    private RefusedPort() throws IOException {
        InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        try (ServerSocket listener = new ServerSocket(0, 1, loopback)) {
            held.bind(new InetSocketAddress(loopback, 0));
            // macOS drops connections to a port that is only bound; one in use by a connection refuses them
            held.connect(listener.getLocalSocketAddress());
            peer = listener.accept();
        }
    }

    public static RefusedPort bind() {
        try {
            return new RefusedPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public int number() {
        return held.getLocalPort();
    }

    @Override
    @SuppressWarnings("PMD.EmptyControlStatement") // the resources are the statement
    public void close() {
        try (held;
                peer) {
            // closes both ends, also when one of them fails to
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
