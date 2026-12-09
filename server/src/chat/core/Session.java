package chat.core;

import chat.protocol.Message;

import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * One connected client device, whatever protocol it speaks.
 *
 * <p>Every session has its own <b>outgoing queue</b> and its own writer thread
 * (owned by the transport). The {@link ChatService} only puts messages into the
 * queue, so a slow or dead phone can never block delivery to the other phones.
 *
 * <p>Subclasses: {@code WsSession} (CMP over WebSocket) and {@code SseSession}
 * (JSON over HTTP/SSE).
 */
public abstract class Session {

    /** If a client falls this far behind it is disconnected (it will re-sync on reconnect). */
    private static final int MAX_QUEUE = 10_000;

    private final String id = UUID.randomUUID().toString();
    private final String protocol;
    private final String remoteAddress;
    private final BlockingQueue<Message> outgoing = new LinkedBlockingQueue<>(MAX_QUEUE);
    private volatile String user;          // set after HELLO
    private volatile boolean closed;
    protected volatile Thread writerThread; // interrupted on close so it stops waiting

    protected Session(String protocol, String remoteAddress) {
        this.protocol = protocol;
        this.remoteAddress = remoteAddress;
    }

    public String id() {
        return id;
    }

    public String protocol() {
        return protocol;
    }

    public String remoteAddress() {
        return remoteAddress;
    }

    public String user() {
        return user;
    }

    void user(String user) {
        this.user = user;
    }

    public boolean isClosed() {
        return closed;
    }

    /**
     * Queues a message for this client. Never blocks. If the queue is full the client
     * is too slow; we disconnect it rather than run out of memory. Nothing is lost,
     * because every chat message is in the {@link MessageStore} and is replayed on reconnect.
     */
    public void deliver(Message m) {
        if (closed) return;
        if (!outgoing.offer(m)) {
            Log.warn("send queue full for " + user + " (" + protocol + "), disconnecting");
            close();
        }
    }

    /** Used by the transport's writer thread: next message to send, or null after the timeout. */
    protected Message nextOutgoing(long timeoutMs) throws InterruptedException {
        return outgoing.poll(timeoutMs, TimeUnit.MILLISECONDS);
    }

    /** Closes the session (idempotent). The transport then calls ChatService.disconnect. */
    public final void close() {
        if (closed) return;
        closed = true;
        Thread w = writerThread;
        if (w != null && w != Thread.currentThread()) w.interrupt();
        try {
            closeTransport();
        } catch (Exception ignored) {
            // the socket may already be gone; nothing else to do
        }
    }

    /** Closes the underlying socket / HTTP exchange. */
    protected abstract void closeTransport();

    @Override
    public String toString() {
        return (user == null ? "?" : user) + "@" + remoteAddress + "/" + protocol;
    }
}
