package chat.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class Metrics {
    private static final class ProtocolStats {
        final AtomicLong active = new AtomicLong();
        final AtomicLong opened = new AtomicLong();
        final AtomicLong framesIn = new AtomicLong();
        final AtomicLong framesOut = new AtomicLong();
        final AtomicLong bytesIn = new AtomicLong();
        final AtomicLong bytesOut = new AtomicLong();
    }

    private static final int HISTORY_SECONDS = 60;

    private final long startMillis = System.currentTimeMillis();
    private final Map<String, ProtocolStats> perProtocol = new ConcurrentHashMap<>();

    private final AtomicLong chatMessages = new AtomicLong();
    private final AtomicLong deliveries = new AtomicLong();
    private final AtomicLong duplicates = new AtomicLong();
    private final AtomicLong replayed = new AtomicLong();
    private final AtomicLong protocolErrors = new AtomicLong();
    private final AtomicLong closedAbruptly = new AtomicLong();
    private final AtomicLong processingNanos = new AtomicLong();
    private final AtomicLong processedCount = new AtomicLong();

    private volatile double msgsPerSec, framesInPerSec, framesOutPerSec, bytesInPerSec, bytesOutPerSec;
    private final Deque<long[]> history = new ArrayDeque<>();
    private long lastMsgs, lastFramesIn, lastFramesOut, lastBytesIn, lastBytesOut;

    private final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "metrics-sampler");
        t.setDaemon(true);
        return t;
    });

    public Metrics() {
        sampler.scheduleAtFixedRate(this::sample, 1, 1, TimeUnit.SECONDS);
    }

    private ProtocolStats stats(String protocol) {
        return perProtocol.computeIfAbsent(protocol, p -> new ProtocolStats());
    }

    public void connectionOpened(String protocol) {
        stats(protocol).active.incrementAndGet();
        stats(protocol).opened.incrementAndGet();
    }

    public void connectionClosed(String protocol, boolean abrupt) {
        stats(protocol).active.decrementAndGet();
        if (abrupt) closedAbruptly.incrementAndGet();
    }

    public void received(String protocol, long bytes) {
        stats(protocol).framesIn.incrementAndGet();
        stats(protocol).bytesIn.addAndGet(bytes);
    }

    public void sent(String protocol, long bytes) {
        stats(protocol).framesOut.incrementAndGet();
        stats(protocol).bytesOut.addAndGet(bytes);
    }

    void chatMessage(int copies) {
        chatMessages.incrementAndGet();
        deliveries.addAndGet(copies);
    }

    void duplicate() {
        duplicates.incrementAndGet();
    }

    void replayed(int n) {
        replayed.addAndGet(n);
    }

    void protocolError() {
        protocolErrors.incrementAndGet();
    }

    void processing(long nanos) {
        processingNanos.addAndGet(nanos);
        processedCount.incrementAndGet();
    }

    private synchronized void sample() {
        long msgs = chatMessages.get();
        long fIn = 0, fOut = 0, bIn = 0, bOut = 0, conns = 0;
        for (ProtocolStats s : perProtocol.values()) {
            fIn += s.framesIn.get();
            fOut += s.framesOut.get();
            bIn += s.bytesIn.get();
            bOut += s.bytesOut.get();
            conns += s.active.get();
        }
        msgsPerSec = msgs - lastMsgs;
        framesInPerSec = fIn - lastFramesIn;
        framesOutPerSec = fOut - lastFramesOut;
        bytesInPerSec = bIn - lastBytesIn;
        bytesOutPerSec = bOut - lastBytesOut;
        lastMsgs = msgs;
        lastFramesIn = fIn;
        lastFramesOut = fOut;
        lastBytesIn = bIn;
        lastBytesOut = bOut;
        history.addLast(new long[]{System.currentTimeMillis(), (long) msgsPerSec, (long) bytesInPerSec,
                (long) bytesOutPerSec, conns});
        while (history.size() > HISTORY_SECONDS) history.removeFirst();
    }

    public synchronized Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        long totalActive = 0;
        Map<String, Object> protocols = new LinkedHashMap<>();
        for (Map.Entry<String, ProtocolStats> e : perProtocol.entrySet()) {
            ProtocolStats s = e.getValue();
            totalActive += s.active.get();
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("activeConnections", s.active.get());
            p.put("totalConnections", s.opened.get());
            p.put("framesIn", s.framesIn.get());
            p.put("framesOut", s.framesOut.get());
            p.put("bytesIn", s.bytesIn.get());
            p.put("bytesOut", s.bytesOut.get());
            protocols.put(e.getKey(), p);
        }
        m.put("uptimeSeconds", (System.currentTimeMillis() - startMillis) / 1000);
        m.put("activeConnections", totalActive);
        m.put("chatMessages", chatMessages.get());
        m.put("deliveries", deliveries.get());
        m.put("duplicatesDropped", duplicates.get());
        m.put("replayedOnReconnect", replayed.get());
        m.put("protocolErrors", protocolErrors.get());
        m.put("abruptDisconnects", closedAbruptly.get());
        long n = processedCount.get();
        m.put("avgProcessingMicros", n == 0 ? 0.0 : Math.round(processingNanos.get() / 1000.0 / n * 10) / 10.0);
        m.put("messagesPerSecond", msgsPerSec);
        m.put("framesInPerSecond", framesInPerSec);
        m.put("framesOutPerSecond", framesOutPerSec);
        m.put("bytesInPerSecond", bytesInPerSec);
        m.put("bytesOutPerSecond", bytesOutPerSec);
        m.put("protocols", protocols);
        java.util.List<Object> hist = new java.util.ArrayList<>();
        for (long[] h : history) hist.add(h);
        m.put("history", hist);
        return m;
    }
}
