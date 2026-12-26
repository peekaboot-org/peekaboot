package org.peekaboot.testingapp.ui;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Stands between the browser and the application and loses the first answer to a POST to one path: the application has
 * read and answered the request, and the browser's connection closes without a word. Counts those POSTs, since the
 * browser reports one it sent again as a single request.
 */
final class AnswerDroppingProxy implements AutoCloseable {

    private final ServerSocket server;
    private final int applicationPort;
    private final String requestLine;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final List<String> posts = new CopyOnWriteArrayList<>();

    AnswerDroppingProxy(int applicationPort, String path) throws IOException {
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        this.applicationPort = applicationPort;
        this.requestLine = "POST " + path + " ";
        Thread.ofVirtual().start(this::accept);
    }

    int port() {
        return server.getLocalPort();
    }

    /** How often the POST came in, resent ones included. */
    int posts() {
        return posts.size();
    }

    private void accept() {
        try {
            while (true) {
                Socket browser = keep(server.accept());
                Socket application = keep(new Socket(InetAddress.getLoopbackAddress(), applicationPort));
                Exchange exchange = new Exchange(browser, application);
                Thread.ofVirtual().start(exchange::forwardRequests);
                Thread.ofVirtual().start(exchange::forwardAnswers);
            }
        } catch (IOException ignored) {
            // close() ends the wait for a connection
        }
    }

    private Socket keep(Socket socket) {
        sockets.add(socket);
        return socket;
    }

    @Override
    public void close() throws IOException {
        server.close();
        for (Socket socket : sockets) {
            socket.close();
        }
    }

    /** One connection of the browser's and the one to the application behind it. */
    private final class Exchange {

        private final Socket browser;
        private final Socket application;
        private volatile boolean dropsTheAnswer;

        private Exchange(Socket browser, Socket application) {
            this.browser = browser;
            this.application = application;
        }

        private void forwardRequests() {
            forward(browser, application, bytes -> {
                // a browser sends the head of a request in one piece, and the next one only after the answer
                if (bytes.startsWith(requestLine)) {
                    posts.add(bytes);
                    dropsTheAnswer = posts.size() == 1;
                }
                return true;
            });
        }

        private void forwardAnswers() {
            forward(application, browser, _ -> !dropsTheAnswer);
        }

        private void forward(Socket from, Socket to, Gate gate) {
            try (from;
                    to) {
                InputStream in = from.getInputStream();
                OutputStream out = to.getOutputStream();
                byte[] buffer = new byte[65_536];
                int length = in.read(buffer);
                while (length >= 0 && gate.lets(new String(buffer, 0, length, StandardCharsets.ISO_8859_1))) {
                    out.write(buffer, 0, length);
                    length = in.read(buffer);
                }
            } catch (IOException ignored) {
                // either side may hang up at any time
            }
        }
    }

    @FunctionalInterface
    private interface Gate {
        boolean lets(String bytes);
    }
}
