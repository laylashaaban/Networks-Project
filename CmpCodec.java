package chat.protocol;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class CmpCodec implements Codec {

    public static final String VERSION = "CMP/1";
    private static final String LEN = "len";
    public static final int MAX_MESSAGE_CHARS = 64 * 1024;

    @Override
    public String name() {
        return "CMP";
    }

    @Override
    public String encode(Message m) {
        StringBuilder sb = new StringBuilder(128);
        sb.append(VERSION).append(' ').append(m.type().name()).append('\n');
        for (Map.Entry<String, String> e : m.fields().entrySet()) {
            String value = e.getValue();
            if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("header value contains a newline: " + e.getKey());
            }
            sb.append(e.getKey()).append(": ").append(value).append('\n');
        }
        if (m.body() != null) {
            sb.append(LEN).append(": ").append(Message.utf8Length(m.body())).append('\n');
        }
        sb.append('\n'); // blank line: end of headers
        if (m.body() != null) {
            sb.append(m.body());
        }
        return sb.toString();
    }

    @Override
    public Message decode(String wire) throws ProtocolException {
        if (wire == null || wire.isEmpty()) throw new ProtocolException("empty CMP message");
        if (wire.length() > MAX_MESSAGE_CHARS) throw new ProtocolException("CMP message too large");

        int headerEnd = wire.indexOf("\n\n");
        if (headerEnd < 0) throw new ProtocolException("CMP: missing empty line after headers");
        String head = wire.substring(0, headerEnd);
        String rest = wire.substring(headerEnd + 2);

        String[] lines = head.split("\n", -1);
        String start = stripCr(lines[0]);
        if (!start.startsWith(VERSION + " ")) {
            throw new ProtocolException("CMP: start line must be '" + VERSION + " <TYPE>', got '" + start + "'");
        }
        Message m = new Message(MessageType.parse(start.substring(VERSION.length() + 1).trim()));

        Integer declaredLen = null;
        Set<String> seen = new HashSet<>();
        for (int i = 1; i < lines.length; i++) {
            String line = stripCr(lines[i]);
            int colon = line.indexOf(": ");
            if (colon <= 0) {
                if (line.endsWith(":") && line.length() > 1) {
                    colon = line.length() - 1;
                } else {
                    throw new ProtocolException("CMP: bad header line '" + line + "'");
                }
            }
            String key = line.substring(0, colon);
            String value = colon + 2 <= line.length() ? line.substring(colon + 2) : "";
            if (!seen.add(key)) throw new ProtocolException("CMP: duplicate header '" + key + "'");
            if (LEN.equals(key)) {
                try {
                    declaredLen = Integer.parseInt(value.trim());
                } catch (NumberFormatException e) {
                    throw new ProtocolException("CMP: len is not a number");
                }
                if (declaredLen < 0) throw new ProtocolException("CMP: negative len");
            } else {
                m.set(key, value);
            }
        }

        if (declaredLen != null) {
            int actual = Message.utf8Length(rest);
            if (actual != declaredLen) {
                throw new ProtocolException("CMP: len says " + declaredLen + " bytes but body has " + actual);
            }
            m.body(rest);
        } else if (!rest.isEmpty()) {
            throw new ProtocolException("CMP: body present but no len header");
        }

        m.validate();
        return m;
    }

    private static String stripCr(String s) {
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }
}
