package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import org.junit.jupiter.api.Test;

class RefusedPortTest {

    private static final int CONNECT_TIMEOUT_MILLIS = 2000;

    /** A connection left hanging ends in a SocketTimeoutException, which is no ConnectException. */
    @Test
    void aConnectionIsRefusedRatherThanLeftHanging() {
        try (RefusedPort refused = RefusedPort.bind()) {
            assertThatThrownBy(() -> connectTo(refused.number())).isInstanceOf(ConnectException.class);
        }
    }

    @Test
    void nobodyElseCanBindThePort() {
        try (RefusedPort refused = RefusedPort.bind()) {
            assertThatThrownBy(() -> bindTo(refused.number())).isInstanceOf(BindException.class);
        }
    }

    private static void connectTo(int port) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), CONNECT_TIMEOUT_MILLIS);
        }
    }

    private static void bindTo(int port) throws IOException {
        try (ServerSocket socket = new ServerSocket()) {
            // on by default outside Windows, and macOS then lets a listener share a held port
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        }
    }
}
