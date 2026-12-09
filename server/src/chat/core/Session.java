package chat.core;

import chat.protocol.Message;

import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public abstract class Session {
    private static final int MAX_QUEUE = 10_000;

    private final String id = UUID.randomUUID().toString();
    private final String protocol;
    private final String remoteAddress;
    private final BlockingQueue<Message> outgoing = new LinkedBlockingQueue<>(MAX_QUEUE);
    private volatile String user;
    private volatile boolean closed;
    private volatile long lastHeard = System.currentTimeMillis();
    protected volatile Thread writerThread;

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

    public void touch() {
        lastHeard = System.currentTimeMillis();
    }

    public long silentForMillis() {
        return System.currentTimeMillis() - lastHeard;
    }

    public boolean isClosed() {
        return closed;
    }

    public void deliver(Message m) {
        if (closed) return;
        if (!outgoing.offer(m)) {
            Log.warn("send queue full for " + user + " (" + protocol + "), disconnecting");
            close();
        }
    }

    protected Message nextOutgoing(long timeoutMs) throws InterruptedException {
        return outgoing.poll(timeoutMs, TimeUnit.MILLISECONDS);
    }

    public final void close() {
        if (closed) return;
        closed = true;
        Thread w = writerThread;
        if (w != null && w != Thread.currentThread()) w.interrupt();
        try {
            closeTransport();
        } catch (Exception ignored) {
        }
    }

    protected abstract void closeTransport();

    @Override
    public String toString() {
        return (user == null ? "?" : user) + "@" + remoteAddress + "/" + protocol;
    }
}
