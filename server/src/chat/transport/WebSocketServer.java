package chat.transport;

import chat.core.ChatService;
import chat.core.Log;
import chat.core.Metrics;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Transport layer for Protocol A: a TCP listening socket that accepts WebSocket clients.
 *
 * <p>One accept thread; each accepted TCP connection is served by its own thread
 * (thread-per-connection), so many phones can be connected at the same time and a
 * problem on one connection never blocks the others.
 */
public final class WebSocketServer {

    /** A socket that sends nothing for this long is considered dead (we ping every 15 s). */
    static final int IDLE_TIMEOUT_MS = 45_000;
    private static final int HANDSHAKE_TIMEOUT_MS = 10_000;

    private final int port;
    private final ChatService service;
    private final Metrics metrics;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ws-connection");
        t.setDaemon(true);
        return t;
    });
    private ServerSocket serverSocket;

    public WebSocketServer(int port, ChatService service, Metrics metrics) {
        this.port = port;
        this.service = service;
        this.metrics = metrics;
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(port), 128); // 0.0.0.0 = every network interface
        Thread acceptor = new Thread(this::acceptLoop, "ws-accept");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            try {
                Socket socket = serverSocket.accept();
                pool.execute(() -> serve(socket));
            } catch (IOException e) {
                if (!serverSocket.isClosed()) Log.warn("accept failed: " + e.getMessage());
            }
        }
    }

    private void serve(Socket socket) {
        String remote = socket.getInetAddress().getHostAddress() + ":" + socket.getPort();
        try {
            socket.setTcpNoDelay(true);            // send small chat frames immediately (no Nagle delay)
            socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            WebSocketConnection conn = WebSocketConnection.accept(socket);
            socket.setSoTimeout(IDLE_TIMEOUT_MS);
            new WsSession(conn, remote, service, metrics).run();
        } catch (IOException e) {
            Log.warn("WebSocket handshake with " + remote + " failed: " + e.getMessage());
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
                // already closed
            }
        }
    }

    public void stop() throws IOException {
        serverSocket.close();
        pool.shutdownNow();
    }
}
