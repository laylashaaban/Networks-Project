package chat.tools;

import chat.core.ChatService;
import chat.core.Log;
import chat.core.Metrics;
import chat.protocol.CmpCodec;
import chat.protocol.JsonCodec;
import chat.protocol.Message;
import chat.protocol.MessageType;
import chat.protocol.ProtocolException;
import chat.transport.HttpGateway;
import chat.transport.WebSocketServer;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Automated tests for every graded requirement that can be checked without phones.
 * Starts a real server on free ports and drives it with bot clients of both protocols.
 *
 * <pre>java -cp out chat.tools.SelfTest</pre>
 */
public final class SelfTest {

    private static int passed, failed;
    private static final long WAIT = 3000;   // max wait for something that should arrive
    private static final long QUIET = 400;   // how long we wait to be sure something does NOT arrive

    public static void main(String[] args) throws Exception {
        Log.setQuiet(true);
        codecTests();
        serverTests();
        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // =====================================================================
    //  Application layer: encapsulation (both protocols)
    // =====================================================================

    private static void codecTests() {
        section("Message encapsulation (CMP and JSON codecs)");
        CmpCodec cmp = new CmpCodec();
        JsonCodec json = new JsonCodec();
        Message m = new Message(MessageType.MSG).set(Message.ID, "abc").set(Message.CHAT, "g:team")
                .set(Message.ENC, false).set(Message.SEQ, 42)
                .body("multi-line\nbody with ünïcödé ✓ and \"quotes\" and \n\n blank lines");
        try {
            Message back = cmp.decode(cmp.encode(m));
            check("CMP round trip keeps fields and body", back.body().equals(m.body()) && back.get("chat").equals("g:team")
                    && back.getLong(Message.SEQ, 0) == 42);
            Message back2 = json.decode(json.encode(m));
            check("JSON round trip keeps fields and body", back2.body().equals(m.body()) && back2.get("chat").equals("g:team")
                    && back2.getLong(Message.SEQ, 0) == 42);
            Message list = new Message(MessageType.GROUP_CREATE).set(Message.CHAT, "g:x").setList(Message.MEMBERS, List.of("a", "b"));
            check("JSON writes lists as arrays", json.encode(list).contains("\"members\":[\"a\",\"b\"]"));
            check("lists survive both codecs", cmp.decode(cmp.encode(list)).getList(Message.MEMBERS).equals(List.of("a", "b"))
                    && json.decode(json.encode(list)).getList(Message.MEMBERS).equals(List.of("a", "b")));
        } catch (ProtocolException e) {
            check("round trips: " + e.getMessage(), false);
        }

        rejects(cmp, "CMP rejects missing blank line", "CMP/1 MSG\nid: 1\nchat: g:a\nlen: 2\nhi");
        rejects(cmp, "CMP rejects wrong len", "CMP/1 MSG\nid: 1\nchat: g:a\nlen: 5\n\nhi");
        rejects(cmp, "CMP rejects body without len", "CMP/1 MSG\nid: 1\nchat: g:a\n\nhi");
        rejects(cmp, "CMP rejects unknown type", "CMP/1 DANCE\nid: 1\n\n");
        rejects(cmp, "CMP rejects wrong version", "CMP/2 MSG\nid: 1\nchat: g:a\nlen: 2\n\nhi");
        rejects(cmp, "CMP rejects duplicate header", "CMP/1 MSG\nid: 1\nid: 2\nchat: g:a\nlen: 2\n\nhi");
        rejects(cmp, "CMP rejects missing required field", "CMP/1 MSG\nchat: g:a\nlen: 2\n\nhi");
        rejects(cmp, "CMP rejects bad header line", "CMP/1 MSG\nthis is not a header\n\n");
        rejects(json, "JSON rejects invalid JSON", "{\"v\":1,\"type\":\"MSG\"");
        rejects(json, "JSON rejects wrong version", "{\"v\":2,\"type\":\"HELLO\",\"user\":\"a\"}");
        rejects(json, "JSON rejects nested objects", "{\"v\":1,\"type\":\"HELLO\",\"user\":{\"x\":1}}");
        rejects(json, "JSON rejects newline inside a field", "{\"v\":1,\"type\":\"HELLO\",\"user\":\"a\\nb\"}");
        rejects(json, "JSON rejects array instead of object", "[1,2,3]");
        rejects(json, "JSON rejects MSG without body", "{\"v\":1,\"type\":\"MSG\",\"id\":\"1\",\"chat\":\"g:a\"}");
    }

    private static void rejects(chat.protocol.Codec codec, String name, String wire) {
        try {
            codec.decode(wire);
            check(name, false);
        } catch (ProtocolException e) {
            check(name, true);
        }
    }

    // =====================================================================
    //  Transport + application layer against a real running server
    // =====================================================================

    private static void serverTests() throws Exception {
        Metrics metrics = new Metrics();
        ChatService service = new ChatService(metrics);
        WebSocketServer ws = new WebSocketServer(0, service, metrics);
        ws.start();
        HttpGateway http = new HttpGateway(0, ws.port(), Path.of("."), service, metrics);
        http.start();
        String host = "127.0.0.1";
        int wsPort = ws.port();
        int httpPort = http.port();

        section("Connections (both protocols, several clients at once)");
        CmpBotClient alice = new CmpBotClient(host, wsPort, "alice");
        JsonBotClient bob = new JsonBotClient(host, httpPort, "bob");
        alice.connect(0);
        bob.connect(0);
        check("CMP client connected (WELCOME + SYNC_DONE)", alice.sid != null);
        check("JSON client connected (WELCOME + SYNC_DONE)", bob.sid != null);
        Message presence = bob.await(m -> m.type() == MessageType.PRESENCE && m.getList(Message.ONLINE).contains("alice")
                && m.getList(Message.ONLINE).contains("bob"), WAIT);
        check("presence lists both users online", presence != null);

        section("Bi-directional messaging across protocols");
        String dm = "dm:alice,bob";
        String id1 = newId();
        alice.send(msg(id1, dm, "hi bob"));
        Message ack1 = alice.await(m -> m.type() == MessageType.ACK && id1.equals(m.get(Message.ID)), WAIT);
        check("sender gets ACK with a sequence number", ack1 != null && ack1.getLong(Message.SEQ, 0) > 0);
        Message got1 = bob.await(m -> m.type() == MessageType.MSG && id1.equals(m.get(Message.ID)), WAIT);
        check("CMP -> JSON delivery, body intact", got1 != null && "hi bob".equals(got1.body()) && "alice".equals(got1.get(Message.FROM)));
        String id2 = newId();
        bob.send(msg(id2, dm, "hi alice ✓"));
        Message got2 = alice.await(m -> m.type() == MessageType.MSG && id2.equals(m.get(Message.ID)), WAIT);
        check("JSON -> CMP delivery, unicode intact", got2 != null && "hi alice ✓".equals(got2.body()));

        section("Encapsulation of special characters (rubric test message)");
        String nasty = "مرحبا يا فريق \"quotes\" 'single' {braces} [x] | pipe \\ backslash literal \\n and \\t typed\n"
                + "second line\n\tthird line with a real tab\nCMP/1 MSG\nlen: 3\n\n{\"v\":1} data: x\n\n";
        String idA = newId();
        alice.send(msg(idA, dm, nasty));
        Message gotA = bob.await(m -> m.type() == MessageType.MSG && idA.equals(m.get(Message.ID)), WAIT);
        check("CMP sender -> JSON receiver: text arrives exactly as typed", gotA != null && nasty.equals(gotA.body()));
        String idB = newId();
        bob.send(msg(idB, dm, nasty));
        Message gotB = alice.await(m -> m.type() == MessageType.MSG && idB.equals(m.get(Message.ID)), WAIT);
        check("JSON sender -> CMP receiver: text arrives exactly as typed", gotB != null && nasty.equals(gotB.body()));
        String[] burst = new String[5];
        for (int i = 0; i < 5; i++) {
            burst[i] = newId();
            alice.send(msg(burst[i], dm, "burst " + (i + 1)));
        }
        boolean separate = true;
        for (int i = 0; i < 5; i++) {
            final String id = burst[i];
            final String text = "burst " + (i + 1);
            Message b = bob.await(m -> m.type() == MessageType.MSG && id.equals(m.get(Message.ID)), WAIT);
            separate &= b != null && text.equals(b.body());
        }
        check("5 quick messages arrive separately, none merged or split", separate);

        section("Keep-alive");
        alice.send(new Message(MessageType.PING));
        check("PING is answered with PONG", alice.await(MessageType.PONG, WAIT) != null);

        section("Server never trusts the sender name");
        String idSpoof = newId();
        alice.send(msg(idSpoof, dm, "spoof").set(Message.FROM, "bob"));
        Message spoof = bob.await(m -> m.type() == MessageType.MSG && idSpoof.equals(m.get(Message.ID)), WAIT);
        check("'from' is set by the server (alice cannot pretend to be bob)", spoof != null && "alice".equals(spoof.get(Message.FROM)));

        section("No duplication");
        long dupsBefore = (Long) metrics.snapshot().get("duplicatesDropped");
        alice.send(msg(id1, dm, "hi bob"));   // same id again, as if the ACK had been lost
        Message ackAgain = alice.await(m -> m.type() == MessageType.ACK && id1.equals(m.get(Message.ID)), WAIT);
        check("re-sent message gets the SAME seq in its ACK", ackAgain != null
                && ackAgain.getLong(Message.SEQ, -1) == ack1.getLong(Message.SEQ, -2));
        Message second = bob.await(m -> m.type() == MessageType.MSG && id1.equals(m.get(Message.ID)), QUIET);
        check("receiver does not get a second copy", second == null);
        check("metrics counted the dropped duplicate", (Long) metrics.snapshot().get("duplicatesDropped") == dupsBefore + 1);

        section("No message loss + instant offline sync");
        long bobLastSeq = service.lastSeq();
        bob.kill();
        Thread.sleep(200);
        String[] offlineIds = {newId(), newId(), newId()};
        for (int i = 0; i < 3; i++) alice.send(msg(offlineIds[i], dm, "while you were away " + i));
        for (String id : offlineIds) alice.await(m -> m.type() == MessageType.ACK && id.equals(m.get(Message.ID)), WAIT);
        JsonBotClient bob2 = new JsonBotClient(host, httpPort, "bob");
        List<Message> replay = new java.util.ArrayList<>();
        bob2.onMessage(m -> {
            if (m.type() == MessageType.MSG) replay.add(m);
        });
        bob2.connect(bobLastSeq);   // connect() returns after SYNC_DONE
        check("all 3 messages sent while offline arrive on reconnect, before SYNC_DONE", replay.size() == 3
                && replay.get(0).get(Message.ID).equals(offlineIds[0]) && replay.get(2).get(Message.ID).equals(offlineIds[2]));
        check("nothing already seen is replayed", replay.stream().noneMatch(m -> m.getLong(Message.SEQ, 0) <= bobLastSeq));

        section("Group chat");
        CmpBotClient carol = new CmpBotClient(host, wsPort, "carol");
        carol.connect(0);
        alice.send(new Message(MessageType.GROUP_CREATE).set(Message.CHAT, "g:team").setList(Message.MEMBERS, List.of("bob")));
        Message infoBob = bob2.await(m -> m.type() == MessageType.GROUP_INFO && "g:team".equals(m.get(Message.CHAT)), WAIT);
        check("invited member receives GROUP_INFO", infoBob != null && infoBob.getList(Message.MEMBERS).containsAll(List.of("alice", "bob")));
        Message notice = bob2.await(m -> m.type() == MessageType.MSG && "*".equals(m.get(Message.FROM)), WAIT);
        check("group shows a system notice", notice != null && notice.body().contains("created the group"));
        String idNo = newId();
        carol.send(msg(idNo, "g:team", "let me in"));
        Message err = carol.await(MessageType.ERROR, WAIT);
        check("non-member cannot post (ERROR with ref)", err != null && idNo.equals(err.get(Message.REF)));
        alice.send(new Message(MessageType.GROUP_ADD).set(Message.CHAT, "g:team").setList(Message.MEMBERS, List.of("carol")));
        check("added member receives GROUP_INFO", carol.await(m -> m.type() == MessageType.GROUP_INFO, WAIT) != null);
        String idG = newId();
        carol.send(msg(idG, "g:team", "hello team"));
        check("group message reaches member A", alice.await(m -> m.type() == MessageType.MSG && idG.equals(m.get(Message.ID)), WAIT) != null);
        check("group message reaches member B (other protocol)", bob2.await(m -> m.type() == MessageType.MSG && idG.equals(m.get(Message.ID)), WAIT) != null);

        bob2.send(new Message(MessageType.GROUP_LEAVE).set(Message.CHAT, "g:team"));
        Message leftInfo = bob2.await(m -> m.type() == MessageType.GROUP_INFO && !m.getList(Message.MEMBERS).contains("bob"), WAIT);
        check("leaver gets member list without themself", leftInfo != null);
        String idAfter = newId();
        alice.send(msg(idAfter, "g:team", "bob is gone"));
        check("remaining member still receives", carol.await(m -> m.type() == MessageType.MSG && idAfter.equals(m.get(Message.ID)), WAIT) != null);
        check("member who left no longer receives", bob2.await(m -> m.type() == MessageType.MSG && idAfter.equals(m.get(Message.ID)), QUIET) == null);

        CmpBotClient carol2 = new CmpBotClient(host, wsPort, "carol");
        List<Message> carolReplay = new java.util.ArrayList<>();
        carol2.onMessage(m -> {
            if (m.type() == MessageType.MSG && "g:team".equals(m.get(Message.CHAT))) carolReplay.add(m);
        });
        carol2.connect(0);
        boolean seesCreation = carolReplay.stream().anyMatch(m -> m.body().contains("created the group"));
        check("late member's history starts when they joined (no older group messages)", !seesCreation && !carolReplay.isEmpty());
        carol2.close();

        section("End-to-end encryption flag is carried untouched");
        String idEnc = newId();
        String cipher = "q83vEjRWeJA=.ciphertext-the-server-cannot-read";
        alice.send(msg(idEnc, "g:team", cipher).set(Message.ENC, true));
        Message enc = carol.await(m -> m.type() == MessageType.MSG && idEnc.equals(m.get(Message.ID)), WAIT);
        check("receiver gets enc=true and the exact ciphertext", enc != null && enc.getBool(Message.ENC) && cipher.equals(enc.body()));

        section("Errors do not break the connection");
        alice.sendRaw("this is not CMP at all");
        check("garbage over WebSocket -> ERROR", alice.await(MessageType.ERROR, WAIT) != null);
        int status = bob2.post("{not json");
        check("garbage over HTTP -> 400", status == 400);
        String idOk = newId();
        alice.send(msg(idOk, dm, "still alive"));
        check("same connections keep working afterwards", bob2.await(m -> m.type() == MessageType.MSG && idOk.equals(m.get(Message.ID)), WAIT) != null);

        section("Closed / broken sockets are handled gracefully");
        carol.kill(); // abrupt: no close frame
        Message off = alice.await(m -> m.type() == MessageType.PRESENCE && !m.getList(Message.ONLINE).contains("carol"), WAIT);
        check("abruptly closed client is detected and marked offline", off != null);
        String idAfterKill = newId();
        alice.send(msg(idAfterKill, dm, "others unaffected"));
        check("other clients are unaffected", bob2.await(m -> m.type() == MessageType.MSG && idAfterKill.equals(m.get(Message.ID)), WAIT) != null);
        try (Socket raw = new Socket(host, wsPort)) {
            OutputStream o = raw.getOutputStream();
            o.write("GET / HTTP/1.1\r\nHost: x\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            o.flush();
            InputStream i = raw.getInputStream();
            String resp = new String(i.readNBytes(12), StandardCharsets.US_ASCII);
            check("non-WebSocket request on the WS port gets 400", resp.startsWith("HTTP/1.1 400"));
        }
        try (Socket raw = new Socket(host, wsPort)) {
            raw.getOutputStream().write(new byte[]{1, 2, 3});
        } // closed mid-handshake
        String idAfterRaw = newId();
        alice.send(msg(idAfterRaw, dm, "still fine"));
        check("server survives broken handshakes", bob2.await(m -> m.type() == MessageType.MSG && idAfterRaw.equals(m.get(Message.ID)), WAIT) != null);

        section("A phone that goes silent (airplane mode) is dropped within 10 s");
        JsonBotClient silentJson = new JsonBotClient(host, httpPort, "erin");
        silentJson.connect(service.lastSeq());
        Socket silentWs = new Socket(host, wsPort);
        silentWs.getOutputStream().write(("GET /chat HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        silentWs.getOutputStream().flush();
        silentWs.getInputStream().readNBytes(12);   // "HTTP/1.1 101": handshake done
        Thread.sleep(300);
        long before = (Long) metrics.snapshot().get("activeConnections");
        silentJson.goSilent();   // stops PINGs, stream stays open: like Wi-Fi vanishing
        long start = System.currentTimeMillis();
        long now = before;
        while (System.currentTimeMillis() - start < 12_000 && now > before - 2) {
            Thread.sleep(250);
            now = (Long) metrics.snapshot().get("activeConnections");
        }
        long took = System.currentTimeMillis() - start;
        check("silent JSON and silent WebSocket clients both dropped (" + took / 1000.0 + " s)", now == before - 2 && took <= 10_000);
        silentWs.close();
        silentJson.close();

        section("Same user on two devices");
        JsonBotClient alicePhone2 = new JsonBotClient(host, httpPort, "alice");
        alicePhone2.connect(service.lastSeq());
        String idMulti = newId();
        bob2.send(msg(idMulti, dm, "to both of your devices"));
        check("device 1 (CMP) receives", alice.await(m -> m.type() == MessageType.MSG && idMulti.equals(m.get(Message.ID)), WAIT) != null);
        check("device 2 (JSON) receives", alicePhone2.await(m -> m.type() == MessageType.MSG && idMulti.equals(m.get(Message.ID)), WAIT) != null);

        section("Server restart detection (epoch)");
        JsonBotClient stale = new JsonBotClient(host, httpPort, "dave");
        boolean[] reset = {false};
        stale.onMessage(m -> {
            if (m.type() == MessageType.WELCOME) reset[0] = m.getBool(Message.RESET);
        });
        stale.connect(999_999); // a seq this server never reached (e.g. server was restarted)
        check("client with an impossible lastSeq is told to reset its log", reset[0]);

        section("Metrics");
        Map<String, Object> snap = metrics.snapshot();
        check("metrics report active connections", ((Long) snap.get("activeConnections")) >= 3);
        check("metrics report per-protocol stats", ((Map<?, ?>) snap.get("protocols")).size() == 2);

        for (BotClient c : List.of(alice, bob2, alicePhone2, stale)) c.close();
        ws.stop();
        http.stop();
    }

    // =====================================================================

    private static Message msg(String id, String chat, String body) {
        return new Message(MessageType.MSG).set(Message.ID, id).set(Message.CHAT, chat)
                .set(Message.ENC, false).set(Message.CLIENT_TS, System.currentTimeMillis()).body(body);
    }

    private static String newId() {
        return UUID.randomUUID().toString().substring(0, 12);
    }

    private static void section(String name) {
        System.out.println();
        System.out.println("== " + name);
    }

    private static void check(String name, boolean ok) {
        if (ok) passed++;
        else failed++;
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name);
    }
}
