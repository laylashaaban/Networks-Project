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

/**
 * Real-time server statistics, shown at /metrics.html (JSON at /metrics).
 *
 * <p>Counters are updated by the transports (bytes, connections) and the
 * {@link ChatService} (routed messages, duplicates, replays, errors). A background
 * task samples them once per second to compute rates (messages/s, bytes/s) and keeps
 * the last 60 seconds of history for the dashboard graph.
 */
public final class Metrics {

    /** Counters kept separately for each application-layer protocol. */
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

    private final AtomicLong chatMessages = new AtomicLong();     // MSG accepted and routed
    private final AtomicLong deliveries = new AtomicLong();       // MSG copies queued to devices
    private final AtomicLong duplicates = new AtomicLong();       // re-sent MSG ignored
    private final AtomicLong replayed = new AtomicLong();         // messages replayed by offline sync
    private final AtomicLong protocolErrors = new AtomicLong();
    private final AtomicLong closedAbruptly = new AtomicLong();   // sockets that died without a close handshake
    private final AtomicLong processingNanos = new AtomicLong();
    private final AtomicLong processedCount = new AtomicLong();

    // rates, computed every second by the sampler
    private volatile double msgsPerSec, framesInPerSec, framesOutPerSec, bytesInPerSec, bytesOutPerSec;
    private final Deque<long[]> history = new ArrayDeque<>(); // [time, msgs/s, bytesIn/s, bytesOut/s, connections]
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

    // ------------------------------------------------------------ updates from transports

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

    // ------------------------------------------------------------ updates from ChatService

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

    // ------------------------------------------------------------ sampling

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

    /** All metrics as a JSON-friendly map. */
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
