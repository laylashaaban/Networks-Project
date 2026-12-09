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

final class WsSession extends Session {
    static final String PROTOCOL = "CMP/WebSocket";
    private static final long PING_EVERY_MS = 3_000;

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
                if (text == null) {
                    clean = true;
                    break;
                }
                touch();
                metrics.received(PROTOCOL, Message.utf8Length(text));
                Message m;
                try {
                    m = codec.decode(text);
                } catch (ProtocolException e) {
                    service.reportBadInput(this, e.getMessage());
                    continue;
                }
                service.handle(this, m);
            }
        } catch (SocketTimeoutException e) {
            chat.core.Log.warn(this + " timed out (no data or pong for too long)");
        } catch (IOException e) {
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
            close();
        }
    }

    @Override
    protected void closeTransport() {
        conn.close();
    }
}
