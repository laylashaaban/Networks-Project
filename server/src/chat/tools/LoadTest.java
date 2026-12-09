package chat.tools;

import chat.core.Log;
import chat.protocol.Message;
import chat.protocol.MessageType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Performance metric: <b>scalability</b> (and a second protocol comparison).
 *
 * <p>For each number of clients N: connect N bot clients, put them all in one group,
 * let one of them send M messages, and measure for every delivered copy the time from
 * "sender wrote it" to "receiver decoded it". All bots run in this one JVM, so they
 * share the same clock and the one-way latency is exact.
 *
 * <pre>
 * java -cp out chat.tools.LoadTest --host 192.168.1.5 --protocol both --clients 1,5,10,25,50 --messages 50
 * </pre>
 * Run it on a second laptop on the same Wi-Fi to include the real network.
 */
public final class LoadTest {

    public static void main(String[] args) throws Exception {
        String host = "127.0.0.1";
        int httpPort = 8080, wsPort = 8081, messages = 50, intervalMs = 20;
        String protocol = "both";
        int[] sizes = {1, 5, 10, 25, 50};
        for (int i = 0; i < args.length - 1; i += 2) {
            String v = args[i + 1];
            switch (args[i]) {
                case "--host" -> host = v;
                case "--http" -> httpPort = Integer.parseInt(v);
                case "--ws" -> wsPort = Integer.parseInt(v);
                case "--messages" -> messages = Integer.parseInt(v);
                case "--interval" -> intervalMs = Integer.parseInt(v);
                case "--protocol" -> protocol = v;
                case "--clients" -> sizes = java.util.Arrays.stream(v.split(",")).mapToInt(Integer::parseInt).toArray();
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        Log.setQuiet(true);
        List<String> protocols = protocol.equals("both") ? List.of("cmp", "json") : List.of(protocol);

        System.out.println("protocol,clients,messages,expected,received,lost,duplicates,avg_ms,p50_ms,p95_ms,max_ms,deliveries_per_s");
        for (String p : protocols) {
            for (int n : sizes) {
                runOnce(p, n, messages, intervalMs, host, httpPort, wsPort);
            }
        }
        System.exit(0);
    }

    private static void runOnce(String protocol, int n, int messages, int intervalMs,
                                String host, int httpPort, int wsPort) throws Exception {
        String run = UUID.randomUUID().toString().substring(0, 4);
        String group = "g:lt" + run + "n" + n;
        List<BotClient> clients = new ArrayList<>();
        List<Double> latencies = new CopyOnWriteArrayList<>();
        Set<String> seen = ConcurrentHashMap.newKeySet();
        AtomicInteger received = new AtomicInteger();
        AtomicInteger duplicates = new AtomicInteger();
        String senderName = "lt" + run + "_0";

        for (int i = 0; i < n; i++) {
            String name = "lt" + run + "_" + i;
            BotClient c = protocol.equals("cmp") ? new CmpBotClient(host, wsPort, name) : new JsonBotClient(host, httpPort, name);
            final int idx = i;
            c.onMessage(m -> {
                if (m.type() != MessageType.MSG || !senderName.equals(m.get(Message.FROM))) return;
                long now = System.nanoTime();
                if (!seen.add(idx + "/" + m.get(Message.ID))) {
                    duplicates.incrementAndGet();
                    return;
                }
                received.incrementAndGet();
                String body = m.body();
                if ((idx != 0 || n == 1) && body.startsWith("t=")) {
                    long sentAt = Long.parseLong(body.substring(2, body.indexOf(';')));
                    latencies.add((now - sentAt) / 1e6);
                }
            });
            c.connect(0);
            clients.add(c);
        }

        BotClient sender = clients.get(0);
        List<String> others = new ArrayList<>();
        for (int i = 1; i < n; i++) others.add(clients.get(i).user());
        sender.send(new Message(MessageType.GROUP_CREATE).set(Message.CHAT, group).setList(Message.MEMBERS, others));
        for (BotClient c : clients) {
            if (c.await(m -> m.type() == MessageType.GROUP_INFO && group.equals(m.get(Message.CHAT)), 10_000) == null) {
                throw new IllegalStateException(c.user() + " never joined " + group);
            }
        }

        String padding = "x".repeat(100);
        long start = System.nanoTime();
        for (int k = 0; k < messages; k++) {
            Message m = new Message(MessageType.MSG)
                    .set(Message.ID, run + "-" + k)
                    .set(Message.CHAT, group)
                    .set(Message.ENC, false)
                    .body("t=" + System.nanoTime() + ";" + padding);
            sender.send(m);
            if (intervalMs > 0) Thread.sleep(intervalMs);
        }
        int expected = messages * n;
        long deadline = System.currentTimeMillis() + 15_000;
        while (received.get() < expected && System.currentTimeMillis() < deadline) Thread.sleep(10);
        double seconds = (System.nanoTime() - start) / 1e9;
        Thread.sleep(300); // give late duplicates a chance to show up

        List<Double> sorted = new ArrayList<>(latencies);
        Collections.sort(sorted);
        double avg = sorted.stream().mapToDouble(d -> d).average().orElse(Double.NaN);
        System.out.printf(java.util.Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%.2f,%.2f,%.2f,%.2f,%.0f%n",
                protocol, n, messages, expected, received.get(), expected - received.get(), duplicates.get(),
                avg, pct(sorted, 50), pct(sorted, 95), sorted.isEmpty() ? Double.NaN : sorted.get(sorted.size() - 1),
                received.get() / seconds);

        sender.send(new Message(MessageType.GROUP_LEAVE).set(Message.CHAT, group));
        for (BotClient c : clients) c.close();
    }

    private static double pct(List<Double> sorted, int p) {
        if (sorted.isEmpty()) return Double.NaN;
        int i = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(i, sorted.size() - 1)));
    }
}
