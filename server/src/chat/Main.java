package chat;

import chat.core.ChatService;
import chat.core.Log;
import chat.core.Metrics;
import chat.net.NetworkInfo;
import chat.transport.HttpGateway;
import chat.transport.WebSocketServer;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Starts the chat server.
 *
 * <pre>
 * java -cp out chat.Main [--http 8080] [--ws 8081] [--client ../client]
 * </pre>
 *
 * Layers started here:
 * <ul>
 *   <li>network/link: {@link NetworkInfo} prints the LAN addresses phones should use;</li>
 *   <li>transport: {@link WebSocketServer} (TCP sockets + WebSocket framing) and
 *       {@link HttpGateway} (HTTP over TCP, incl. Server-Sent Events);</li>
 *   <li>application: {@link ChatService} with the CMP and JSON protocols.</li>
 * </ul>
 */
public final class Main {

    public static void main(String[] args) throws Exception {
        int httpPort = 8080;
        int wsPort = 8081;
        Path clientDir = null;
        for (int i = 0; i < args.length - 1; i += 2) {
            switch (args[i]) {
                case "--http" -> httpPort = Integer.parseInt(args[i + 1]);
                case "--ws" -> wsPort = Integer.parseInt(args[i + 1]);
                case "--client" -> clientDir = Path.of(args[i + 1]);
                default -> {
                    System.err.println("unknown option " + args[i]);
                    System.exit(1);
                }
            }
        }
        if (clientDir == null) clientDir = findClientDir();

        Metrics metrics = new Metrics();
        ChatService service = new ChatService(metrics);
        new WebSocketServer(wsPort, service, metrics).start();
        new HttpGateway(httpPort, wsPort, clientDir, service, metrics).start();

        Log.info("serving web client from " + clientDir.toAbsolutePath().normalize());
        NetworkInfo.printBanner(httpPort, wsPort);
        Thread.currentThread().join(); // run until Ctrl+C
    }

    /** Finds the client folder whether the server is started from the repo root or from server/. */
    private static Path findClientDir() {
        for (String candidate : new String[]{"client", "../client"}) {
            Path p = Path.of(candidate);
            if (Files.isRegularFile(p.resolve("index.html"))) return p;
        }
        System.err.println("Cannot find the client folder. Start from the repo root or pass --client <dir>.");
        System.exit(1);
        return null;
    }
}
