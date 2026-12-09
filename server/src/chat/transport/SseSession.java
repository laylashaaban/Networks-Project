package chat.transport;

import chat.core.Session;
import com.sun.net.httpserver.HttpExchange;

final class SseSession extends Session {

    static final String PROTOCOL = "JSON/HTTP-SSE";

    private final HttpExchange exchange;

    SseSession(HttpExchange exchange, String remote) {
        super(PROTOCOL, remote);
        this.exchange = exchange;
    }

    void bindWriter(Thread t) {
        writerThread = t;
    }
    chat.protocol.Message next(long timeoutMs) throws InterruptedException {
        return nextOutgoing(timeoutMs);
    }

    @Override
    protected void closeTransport() {
        exchange.close();
    }
}
