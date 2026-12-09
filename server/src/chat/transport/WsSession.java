package chat.transport;

import chat.core.ChatService;
import chat.core.Metrics;
import chat.core.Session;
import chat.protocol.CmpCodec;
import chat.protocol.Codec;
import chat.protocol.Message;
import chat.protocol.ProtocolException;

import java.io.IOException;
import java.net.SocketTimeoutException;

/**
 * A client using <b>Protocol A: CMP over WebSocket</b>.
 *
 * <p>Two threads per client:
 * <ul>
 *   <li><b>reader</b> (the thread that runs {@link #run()}): reads frames, decodes CMP,
 *       hands messages to the {@link ChatService};</li>
 *   <li><b>writer</b>: takes messages from this session's queue, encodes them as CMP and
 *       writes them; every 15 s of silence it sends a WebSocket ping so dead phones are
 *       noticed (the socket read times out after 45 s without any frame).</li>
 * </ul>
 * Any failure ends only this client's threads; other clients are not affected.
 */
final class WsSession extends Session {

    static final String PROTOCOL = "CMP/WebSocket";
    private static final long PING_EVERY_MS = 15_000;

    private final WebSocketConnection conn;
    private final ChatService service;
    private final Metrics metrics;
    private final Codec codec = new CmpCodec();

    WsSession(WebSocketConnection conn, String remote, ChatService service, Metrics metrics) {
        super(PROTOCOL, remote);
        this.conn = conn;
        this.service = service;
        this.metrics = metrics;
    }

    /** Runs the reader loop until the connection ends. */
    void run() {
        metrics.connectionOpened(PROTOCOL);
        Thread writer = new Thread(this::writeLoop, "ws-writer-" + remoteAddress());
        writer.setDaemon(true);
        writerThread = writer;
        writer.start();
        boolean clean = false;
        try {
            while (!isClosed()) {
                String text = conn.readText();
                if (text == null) { // peer sent a close frame
                    clean = true;
                    break;
                }
                metrics.received(PROTOCOL, Message.utf8Length(text));
                Message m;
                try {
                    m = codec.decode(text);
                } catch (ProtocolException e) {
                    service.reportBadInput(this, e.getMessage()); // tell the client, keep the connection
                    continue;
                }
                service.handle(this, m);
            }
        } catch (SocketTimeoutException e) {
            chat.core.Log.warn(this + " timed out (no data or pong for too long)");
        } catch (IOException e) {
            // phone went away, Wi-Fi dropped, app closed without a close frame...
        } finally {
            service.disconnect(this);
            close();
            metrics.connectionClosed(PROTOCOL, !clean);
        }
    }

    private void writeLoop() {
        try {
            while (!isClosed()) {
                Message m = nextOutgoing(PING_EVERY_MS);
                if (m == null) {
                    conn.sendPing();
                    continue;
                }
                int bytes = conn.sendText(codec.encode(m));
                metrics.sent(PROTOCOL, bytes);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            close(); // reader thread will notice and clean up
        }
    }

    @Override
    protected void closeTransport() {
        conn.close();
    }
}
