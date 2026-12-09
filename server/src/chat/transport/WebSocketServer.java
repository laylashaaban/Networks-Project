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

public final class WebSocketServer {
    static final int IDLE_TIMEOUT_MS = 8_000;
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
        serverSocket.bind(new InetSocketAddress(port), 128);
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
            socket.setTcpNoDelay(true);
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
            }
        }
    }

    public void stop() throws IOException {
        serverSocket.close();
        pool.shutdownNow();
    }
}
