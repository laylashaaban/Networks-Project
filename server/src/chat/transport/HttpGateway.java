package chat.transport;

import chat.core.ChatService;
import chat.core.Metrics;
import chat.core.Session;
import chat.protocol.ChatId;
import chat.protocol.Json;
import chat.protocol.JsonCodec;
import chat.protocol.Message;
import chat.protocol.MessageType;
import chat.protocol.ProtocolException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;

public final class HttpGateway {

    private static final long SSE_HEARTBEAT_MS = 15_000;
    private static final long SSE_SILENCE_LIMIT_MS = 8_000;
    private static final int MAX_POST_BYTES = 64 * 1024;

    private final int port;
    private final int wsPort;
    private final Path clientDir;
    private final ChatService service;
    private final Metrics metrics;
    private final JsonCodec codec = new JsonCodec();
    private HttpServer server;

    public HttpGateway(int port, int wsPort, Path clientDir, ChatService service, Metrics metrics) {
        this.port = port;
        this.wsPort = wsPort;
        this.clientDir = clientDir.toAbsolutePath().normalize();
        this.service = service;
        this.metrics = metrics;
    }

    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(port), 128);
        server.createContext("/api/config", this::config);
        server.createContext("/api/events", this::events);
        server.createContext("/api/send", this::send);
        server.createContext("/metrics", this::metricsJson);
        server.createContext("/", this::staticFile);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "http");
            t.setDaemon(true);
            return t;
        }));
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public void stop() {
        server.stop(0);
    }

    private void config(HttpExchange ex) throws IOException {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("wsPort", wsPort);
        cfg.put("epoch", service.epoch());
        cfg.put("lastSeq", service.lastSeq());
        respond(ex, 200, "application/json", Json.write(cfg));
    }

    private void events(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equals("GET")) {
            respond(ex, 405, "text/plain", "GET only");
            return;
        }
        Map<String, String> q = query(ex);
        String user = q.get("user");
        if (!ChatId.isValidUser(user)) {
            respond(ex, 400, "text/plain", "invalid user name");
            return;
        }

        String remote = ex.getRemoteAddress().getAddress().getHostAddress() + ":" + ex.getRemoteAddress().getPort();
        SseSession session = new SseSession(ex, remote);
        session.bindWriter(Thread.currentThread());
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(200, 0); 
        metrics.connectionOpened(SseSession.PROTOCOL);

        Message hello = new Message(MessageType.HELLO)
                .set(Message.USER, user)
                .set(Message.LAST_SEQ, q.getOrDefault("lastSeq", "0"))
                .set(Message.EPOCH, q.get("epoch"));
        service.handle(session, hello);

        OutputStream out = ex.getResponseBody();
        try {
            write(out, ": connected\n\n");
            long lastWrite = System.currentTimeMillis();
            while (!session.isClosed()) {
                Message m = session.next(1000);
                if (m == null) {
                    if (session.silentForMillis() > SSE_SILENCE_LIMIT_MS) break;
                    if (System.currentTimeMillis() - lastWrite > SSE_HEARTBEAT_MS) {
                        write(out, ": ping\n\n");
                        lastWrite = System.currentTimeMillis();
                    }
                    continue;
                }
                lastWrite = System.currentTimeMillis();
                byte[] event = ("data: " + codec.encode(m) + "\n\n").getBytes(StandardCharsets.UTF_8);
                out.write(event);
                out.flush();
                metrics.sent(SseSession.PROTOCOL, event.length);
            }
        } catch (InterruptedException e) {
            // session.close() interrupted us: the session is over
        } catch (IOException e) {
            // phone closed the stream or the network dropped
        } finally {
            Thread.interrupted(); 
            service.disconnect(session);
            session.close();
            metrics.connectionClosed(SseSession.PROTOCOL, true);
        }
    }

    private static void write(OutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private void send(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equals("POST")) {
            respond(ex, 405, "text/plain", "POST only");
            return;
        }
        Session session = service.findSession(query(ex).get("sid"));
        if (session == null || session.isClosed()) {
            respond(ex, 410, "application/json", "{\"error\":\"unknown or expired session\"}");
            return;
        }
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = in.readNBytes(MAX_POST_BYTES + 1);
        }
        if (body.length > MAX_POST_BYTES) {
            respond(ex, 413, "application/json", "{\"error\":\"message too large\"}");
            return;
        }
        session.touch();
        metrics.received(SseSession.PROTOCOL, body.length);
        try {
            Message m = codec.decode(new String(body, StandardCharsets.UTF_8));
            service.handle(session, m);   
            respond(ex, 202, "application/json", "{\"ok\":true}");
        } catch (ProtocolException e) {
            service.reportBadInput(session, e.getMessage());
            respond(ex, 400, "application/json", Json.write(Map.of("error", e.getMessage())));
        }
    }


    private void metricsJson(HttpExchange ex) throws IOException {
        if (!ex.getRequestURI().getPath().equals("/metrics")) {
            staticFile(ex);
            return;
        }
        Map<String, Object> all = new LinkedHashMap<>(metrics.snapshot());
        all.put("server", service.snapshot());
        respond(ex, 200, "application/json", Json.write(all));
    }

    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8",
            "css", "text/css; charset=utf-8",
            "js", "application/javascript; charset=utf-8",
            "json", "application/json",
            "png", "image/png",
            "svg", "image/svg+xml",
            "ico", "image/x-icon");

    private void staticFile(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";
        Path file = clientDir.resolve(path.substring(1)).normalize();
        // never serve anything outside the client folder (blocks "../" tricks)
        if (!file.startsWith(clientDir) || !Files.isRegularFile(file)) {
            respond(ex, 404, "text/plain", "not found");
            return;
        }
        String name = file.getFileName().toString();
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        byte[] data = Files.readAllBytes(file);
        ex.getResponseHeaders().set("Content-Type", TYPES.getOrDefault(ext, "application/octet-stream"));
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(200, data.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(data);
        }
    }
    //  Helpers
      private static void respond(HttpExchange ex, int status, String type, String body) throws IOException {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(status, data.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(data);
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> q = new HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null) return q;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            q.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return q;
    }
}
