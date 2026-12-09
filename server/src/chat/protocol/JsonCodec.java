package chat.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class JsonCodec implements Codec {

    public static final int VERSION = 1;
    public static final int MAX_MESSAGE_CHARS = 64 * 1024;

    private static final Set<String> NUMBER_FIELDS =
            Set.of(Message.SEQ, Message.TS, Message.CLIENT_TS, Message.LAST_SEQ, Message.COUNT);
    private static final Set<String> BOOLEAN_FIELDS = Set.of(Message.ENC, Message.RESET);
    private static final Set<String> LIST_FIELDS = Set.of(Message.MEMBERS, Message.USERS, Message.ONLINE);

    @Override
    public String name() {
        return "JSON";
    }

    @Override
    public String encode(Message m) {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("v", VERSION);
        obj.put("type", m.type().name());
        for (Map.Entry<String, String> e : m.fields().entrySet()) {
            String k = e.getKey();
            if (NUMBER_FIELDS.contains(k)) {
                long n = m.getLong(k, Long.MIN_VALUE);
                obj.put(k, n == Long.MIN_VALUE ? e.getValue() : (Object) n);
            } else if (BOOLEAN_FIELDS.contains(k)) {
                obj.put(k, m.getBool(k));
            } else if (LIST_FIELDS.contains(k)) {
                obj.put(k, m.getList(k));
            } else {
                obj.put(k, e.getValue());
            }
        }
        if (m.body() != null) obj.put("body", m.body());
        return Json.write(obj);
    }

    @Override
    public Message decode(String wire) throws ProtocolException {
        if (wire == null || wire.isBlank()) throw new ProtocolException("empty JSON message");
        if (wire.length() > MAX_MESSAGE_CHARS) throw new ProtocolException("JSON message too large");

        Object parsed = Json.parse(wire);
        if (!(parsed instanceof Map<?, ?> obj)) throw new ProtocolException("JSON message must be an object");

        Object v = obj.get("v");
        if (!(v instanceof Long version) || version != VERSION) {
            throw new ProtocolException("JSON: field v must be " + VERSION);
        }
        Object type = obj.get("type");
        if (!(type instanceof String typeName)) throw new ProtocolException("JSON: field type must be a string");
        Message m = new Message(MessageType.parse(typeName));

        for (Map.Entry<?, ?> e : obj.entrySet()) {
            String key = (String) e.getKey();
            Object value = e.getValue();
            if (key.equals("v") || key.equals("type")) continue;
            if (key.equals("body")) {
                if (value == null) continue;
                if (!(value instanceof String body)) throw new ProtocolException("JSON: body must be a string");
                m.body(body);
                continue;
            }
            m.set(key, toFieldValue(key, value));
        }
        m.validate();
        return m;
    }

    private static String toFieldValue(String key, Object value) throws ProtocolException {
        if (value == null) return "";
        if (value instanceof String s) return s;
        if (value instanceof Long n) return Long.toString(n);
        if (value instanceof Double d) {
            if (d == Math.rint(d) && !d.isInfinite()) return Long.toString(d.longValue());
            throw new ProtocolException("JSON: field '" + key + "' must be a whole number");
        }
        if (value instanceof Boolean b) return b.toString();
        if (value instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof String s) || s.contains(",")) {
                    throw new ProtocolException("JSON: list '" + key + "' must contain plain strings");
                }
                parts.add(s);
            }
            return String.join(",", parts);
        }
        throw new ProtocolException("JSON: nested objects are not allowed (field '" + key + "')");
    }
}
