package chat.tools;

import chat.protocol.CmpCodec;
import chat.protocol.Message;
import chat.protocol.MessageType;
import chat.protocol.ProtocolException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletionStage;

public final class CmpBotClient extends BotClient {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private final String url;
    private final CmpCodec codec = new CmpCodec();
    private WebSocket ws;

    public CmpBotClient(String host, int wsPort, String user) {
        super(user);
        this.url = "ws://" + host + ":" + wsPort + "/chat";
    }

    @Override
    public void connect(long lastSeq) throws Exception {
        ws = HTTP.newWebSocketBuilder().buildAsync(URI.create(url), new WebSocket.Listener() {
            private final StringBuilder partial = new StringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                partial.append(data);
                if (last) {
                    String text = partial.toString();
                    partial.setLength(0);
                    try {
                        received(codec.decode(text));
                    } catch (ProtocolException e) {
                        System.err.println(user + ": undecodable message from server: " + e.getMessage());
                    }
                }
                w.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onBinary(WebSocket w, ByteBuffer data, boolean last) {
                w.request(1);
                return null;
            }
        }).join();
        send(hello(lastSeq));
        if (await(MessageType.SYNC_DONE, 10_000) == null) throw new IllegalStateException(user + ": no SYNC_DONE");
    }

    @Override
    public synchronized void send(Message m) {
        sendRaw(codec.encode(m));
    }

    public synchronized void sendRaw(String text) {
        ws.sendText(text, true).join(); 
    }

    @Override
    public void kill() {
        if (ws != null) ws.abort();
    }

    @Override
    public void close() {
        if (ws == null) return;
        try {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
        } catch (Exception e) {
            ws.abort();
        }
    }
}
