package chat.tools;

import chat.protocol.JsonCodec;
import chat.protocol.Message;
import chat.protocol.MessageType;
import chat.protocol.ProtocolException;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Bot client speaking Protocol B (JSON over HTTP POST + Server-Sent Events). */
public final class JsonBotClient extends BotClient {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final String base;
    private final JsonCodec codec = new JsonCodec();
    private volatile InputStream stream;
    private Thread reader;
    private volatile boolean keepAlive = true;

    public JsonBotClient(String host, int httpPort, String user) {
        super(user);
        this.base = "http://" + host + ":" + httpPort;
    }

    @Override
    public void connect(long lastSeq) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/events?user=" + user + "&lastSeq=" + lastSeq))
                .header("Accept", "text/event-stream").GET().build();
        HttpResponse<InputStream> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() != 200) throw new IllegalStateException(user + ": events returned " + resp.statusCode());
        stream = resp.body();
        reader = new Thread(this::readEvents, "sse-" + user);
        reader.setDaemon(true);
        reader.start();
        if (await(MessageType.SYNC_DONE, 10_000) == null) throw new IllegalStateException(user + ": no SYNC_DONE");
        Thread pinger = new Thread(this::pingLoop, "ping-" + user);
        pinger.setDaemon(true);
        pinger.start();
    }

    /** Like a phone: send PING every 3 s so the server knows we are still here. */
    private void pingLoop() {
        try {
            while (keepAlive && stream != null) {
                Thread.sleep(3000);
                if (keepAlive) post(codec.encode(new Message(MessageType.PING)));
            }
        } catch (Exception e) {
            // stream gone or interrupted: stop pinging
        }
    }

    /** Stops the PINGs but leaves the connection open - simulates a phone that lost Wi-Fi silently. */
    public void goSilent() {
        keepAlive = false;
    }

    /** Parses the SSE stream: lines "data: <json>", events separated by a blank line. */
    private void readEvents() {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("data: ")) {
                    data.append(line, 6, line.length());
                } else if (line.isEmpty() && data.length() > 0) {
                    try {
                        received(codec.decode(data.toString()));
                    } catch (ProtocolException e) {
                        System.err.println(user + ": undecodable event: " + e.getMessage());
                    }
                    data.setLength(0);
                }
            }
        } catch (Exception e) {
            // stream closed
        }
    }

    @Override
    public void send(Message m) throws Exception {
        int status = post(codec.encode(m));
        if (status != 202) throw new IllegalStateException(user + ": send returned HTTP " + status);
    }

    /** Posts any text (used to test error handling). Returns the HTTP status. */
    public int post(String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/send?sid=" + sid))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HTTP.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Override
    public void kill() {
        close();
    }

    @Override
    public void close() {
        keepAlive = false;
        try {
            if (stream != null) stream.close();
        } catch (Exception ignored) {
            // already closed
        }
    }
}
