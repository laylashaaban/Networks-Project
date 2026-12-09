package chat.transport;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class WebSocketConnection {
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_HANDSHAKE_BYTES = 8192;
    private static final int MAX_MESSAGE_BYTES = 256 * 1024;

    private static final int OP_CONTINUATION = 0x0;
    private static final int OP_TEXT = 0x1;
    private static final int OP_BINARY = 0x2;
    private static final int OP_CLOSE = 0x8;
    private static final int OP_PING = 0x9;
    private static final int OP_PONG = 0xA;

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final String path;
    private volatile boolean closeSent;
    private volatile boolean closeReceived;

    private WebSocketConnection(Socket socket, DataInputStream in, OutputStream out, String path) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.path = path;
    }

    public String path() {
        return path;
    }

    public boolean closedCleanly() {
        return closeReceived;
    }

    public static WebSocketConnection accept(Socket socket) throws IOException {
        InputStream raw = new BufferedInputStream(socket.getInputStream());
        OutputStream out = new BufferedOutputStream(socket.getOutputStream());

        String request = readHttpHead(raw);
        String[] lines = request.split("\r\n");
        String[] requestLine = lines[0].split(" ");
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
            }
        }

        String key = headers.get("sec-websocket-key");
        boolean isUpgrade = requestLine.length >= 3 && requestLine[0].equals("GET")
                && "websocket".equalsIgnoreCase(headers.get("upgrade"))
                && key != null && !key.isEmpty();
        if (!isUpgrade) {
            String body = "This port only speaks WebSocket (CMP protocol). Open the HTTP port in a browser.\n";
            out.write(("HTTP/1.1 400 Bad Request\r\nContent-Type: text/plain\r\nContent-Length: " + body.length()
                    + "\r\nConnection: close\r\n\r\n" + body).getBytes(StandardCharsets.US_ASCII));
            out.flush();
            throw new IOException("not a WebSocket upgrade request");
        }

        String accept = Base64.getEncoder().encodeToString(sha1((key + GUID).getBytes(StandardCharsets.US_ASCII)));
        out.write(("HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        return new WebSocketConnection(socket, new DataInputStream(raw), out, requestLine[1]);
    }

    private static String readHttpHead(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int last4 = 0;
        while (last4 != 0x0D0A0D0A) {
            int b = in.read();
            if (b < 0) throw new EOFException("connection closed during handshake");
            buf.write(b);
            if (buf.size() > MAX_HANDSHAKE_BYTES) throw new IOException("handshake too large");
            last4 = (last4 << 8) | b;
        }
        return buf.toString(StandardCharsets.US_ASCII);
    }

    private static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public String readText() throws IOException {
        ByteArrayOutputStream message = null;
        while (true) {
            int b0 = in.readUnsignedByte();
            int b1 = in.readUnsignedByte();
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) len = in.readUnsignedShort();
            else if (len == 127) len = in.readLong();

            if ((b0 & 0x70) != 0) throw protocolError(1002, "reserved bits set");
            if (!masked) throw protocolError(1002, "client frames must be masked");
            if (len < 0 || len > MAX_MESSAGE_BYTES) throw protocolError(1009, "frame too large");

            byte[] mask = new byte[4];
            in.readFully(mask);
            byte[] payload = new byte[(int) len];
            in.readFully(payload);
            for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];

            if (opcode >= 0x8) {
                if (!fin || len > 125) throw protocolError(1002, "bad control frame");
                switch (opcode) {
                    case OP_CLOSE -> {
                        closeReceived = true;
                        sendClose(payload.length >= 2 ? ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF) : 1000);
                        return null;
                    }
                    case OP_PING -> writeFrame(OP_PONG, payload);
                    case OP_PONG -> {  }
                    default -> throw protocolError(1002, "unknown control opcode " + opcode);
                }
                continue;
            }

            if (opcode == OP_BINARY) throw protocolError(1003, "binary frames are not supported (CMP is text)");
            if (opcode == OP_TEXT) {
                if (message != null) throw protocolError(1002, "new message before previous one finished");
                message = new ByteArrayOutputStream();
            } else if (opcode == OP_CONTINUATION) {
                if (message == null) throw protocolError(1002, "continuation without a start frame");
            } else {
                throw protocolError(1002, "unknown opcode " + opcode);
            }
            message.write(payload);
            if (message.size() > MAX_MESSAGE_BYTES) throw protocolError(1009, "message too large");
            if (fin) return decodeUtf8(message.toByteArray());
        }
    }

    private String decodeUtf8(byte[] bytes) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw protocolError(1007, "text frame is not valid UTF-8");
        }
    }

    private IOException protocolError(int closeCode, String reason) {
        try {
            sendClose(closeCode);
        } catch (IOException ignored) {
        }
        return new IOException("WebSocket protocol error: " + reason);
    }

    public int sendText(String text) throws IOException {
        return writeFrame(OP_TEXT, text.getBytes(StandardCharsets.UTF_8));
    }

    public void sendPing() throws IOException {
        writeFrame(OP_PING, new byte[0]);
    }

    public void sendClose(int code) throws IOException {
        if (closeSent) return;
        closeSent = true;
        writeFrame(OP_CLOSE, new byte[]{(byte) (code >> 8), (byte) code});
    }

    private synchronized int writeFrame(int opcode, byte[] payload) throws IOException {
        int headerLen;
        out.write(0x80 | opcode);
        if (payload.length <= 125) {
            out.write(payload.length);
            headerLen = 2;
        } else if (payload.length <= 0xFFFF) {
            out.write(126);
            out.write(payload.length >> 8);
            out.write(payload.length);
            headerLen = 4;
        } else {
            out.write(127);
            long l = payload.length;
            for (int i = 7; i >= 0; i--) out.write((int) (l >> (8 * i)));
            headerLen = 10;
        }
        out.write(payload);
        out.flush();
        return headerLen + payload.length;
    }

    public void close() {
        try {
            sendClose(1000);
        } catch (IOException ignored) {
        }
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
