package chat.protocol;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

public final class Message {

    public static final String ID = "id";             // client-generated unique id (used for de-duplication)
    public static final String SEQ = "seq";           // server-assigned global sequence number
    public static final String FROM = "from";         // sender user name (set by the server, never trusted from client)
    public static final String CHAT = "chat";         // "dm:layla,haya" or "g:groupname"
    public static final String TS = "ts";             // server timestamp (ms since epoch)
    public static final String CLIENT_TS = "clientTs";// sender's clock when the message was sent (for latency tests)
    public static final String ENC = "enc";           // "true" if the body is end-to-end encrypted
    public static final String USER = "user";         // user name in HELLO / WELCOME
    public static final String LAST_SEQ = "lastSeq";  // highest seq the client already has (offline sync)
    public static final String EPOCH = "epoch";       // random id of the server run (detects server restarts)
    public static final String SID = "sid";           // session id (used by the HTTP protocol to identify the sender)
    public static final String MEMBERS = "members";   // list of user names
    public static final String USERS = "users";       // list of all known users
    public static final String ONLINE = "online";     // list of online users
    public static final String ERROR = "error";       // error text
    public static final String REF = "ref";           // id of the message an ACK/ERROR refers to
    public static final String RESET = "reset";       // "true" in WELCOME when the client must drop its old log
    public static final String COUNT = "count";       // number of replayed messages in SYNC_DONE

    private static final Pattern KEY = Pattern.compile("[A-Za-z][A-Za-z0-9]{0,31}");
  
    public static final int MAX_FIELD_LENGTH = 2048;
    public static final int MAX_BODY_BYTES = 16 * 1024;

    private final MessageType type;
    private final Map<String, String> fields = new LinkedHashMap<>();
    private String body; // null = no body

    public Message(MessageType type) {
        this.type = Objects.requireNonNull(type);
    }

    public MessageType type() {
        return type;
    }

    public String get(String key) {
        return fields.get(key);
    }

    public boolean has(String key) {
        return fields.containsKey(key);
    }

    public Message set(String key, Object value) {
        if (value == null) {
            fields.remove(key);
        } else {
            fields.put(key, String.valueOf(value));
        }
        return this;
    }

    public long getLong(String key, long fallback) {
        String v = fields.get(key);
        if (v == null || v.isEmpty()) return fallback;
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public boolean getBool(String key) {
        String v = fields.get(key);
        return "true".equalsIgnoreCase(v) || "1".equals(v);
    }

    public List<String> getList(String key) {
        String v = fields.get(key);
        if (v == null || v.isBlank()) return new ArrayList<>();
        List<String> out = new ArrayList<>();
        for (String part : v.split(",")) {
            String p = part.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    public Message setList(String key, Collection<String> values) {
        return set(key, String.join(",", values));
    }

    public Map<String, String> fields() {
        return Collections.unmodifiableMap(fields);
    }


    public String body() {
        return body;
    }

    public Message body(String body) {
        this.body = body;
        return this;
    }

    public static int utf8Length(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }


    public void validate() throws ProtocolException {
        for (String req : type.requiredFields()) {
            if (!fields.containsKey(req)) {
                throw new ProtocolException(type + " is missing required field '" + req + "'");
            }
        }
        for (Map.Entry<String, String> e : fields.entrySet()) {
            if (!KEY.matcher(e.getKey()).matches()) {
                throw new ProtocolException("bad field name: '" + e.getKey() + "'");
            }
            String v = e.getValue();
            if (v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) {
                throw new ProtocolException("field '" + e.getKey() + "' must be a single line");
            }
            if (v.length() > MAX_FIELD_LENGTH) {
                throw new ProtocolException("field '" + e.getKey() + "' is too long");
            }
        }
        if (type == MessageType.MSG && (body == null || body.isEmpty())) {
            throw new ProtocolException("MSG must have a non-empty body");
        }
        if (body != null && utf8Length(body) > MAX_BODY_BYTES) {
            throw new ProtocolException("body larger than " + MAX_BODY_BYTES + " bytes");
        }
    }

    public Message copy() {
        Message m = new Message(type);
        m.fields.putAll(fields);
        m.body = body;
        return m;
    }

    @Override
    public String toString() {
        String b = body == null ? "" : " body=" + (body.length() > 40 ? body.substring(0, 40) + "..." : body);
        return type + " " + fields + b;
    }

    public static List<String> list(String... values) {
        return Arrays.asList(values);
    }
}
