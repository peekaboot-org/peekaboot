package org.peekaboot.testingapp.integration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/** A loopback port that is bound and never listening, so it stays ours and every connection to it is refused. */
public final class RefusedPort implements AutoCloseable {

    private final Socket held = new Socket();

    private RefusedPort() {}

    public static RefusedPort bind() {
        RefusedPort refused = new RefusedPort();
        try {
            refused.held.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return refused;
    }

    public int number() {
        return held.getLocalPort();
    }

    @Override
    public void close() {
        try {
            held.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
