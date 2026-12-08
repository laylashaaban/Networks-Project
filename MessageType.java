package chat.protocol;

/**
 * Every kind of message the application layer knows about.
 *
 * <p>Both application-layer protocols (CMP and JSON) carry exactly the same message
 * types; they only differ in how a message is written on the wire.
 *
 * <p>Each type lists the fields that MUST be present, so that both codecs can reject
 * a malformed message in the same way (see {@link Message#validate()}).
 */
public enum MessageType {
    // ---- client -> server ----
    /** First message on every connection: who am I and what was the last message I saw. */
    HELLO(Message.USER),
    /** A chat message for a direct chat ("dm:a,b") or a group ("g:name"). */
    MSG(Message.ID, Message.CHAT),
    /** Create a group. members = comma separated user names (creator is added automatically). */
    GROUP_CREATE(Message.CHAT, Message.MEMBERS),
    /** Add members to an existing group (only a member may do this). */
    GROUP_ADD(Message.CHAT, Message.MEMBERS),
    /** Leave a group. */
    GROUP_LEAVE(Message.CHAT),

    // ---- server -> client ----
    /** Answer to HELLO: session id, server epoch, latest sequence number. */
    WELCOME(Message.USER, Message.SID),
    /** "I stored your message id=X under sequence number seq=N" (server-side receipt). */
    ACK(Message.ID, Message.SEQ),
    /** End of the offline-sync replay that follows WELCOME. */
    SYNC_DONE(Message.SEQ),
    /** Who exists and who is online right now. */
    PRESENCE(Message.USERS, Message.ONLINE),
    /** Current member list of a group (sent on join, change and connect). */
    GROUP_INFO(Message.CHAT, Message.MEMBERS),
    /** Something was wrong with a message the client sent. ref = id of that message, if any. */
    ERROR(Message.ERROR);

    private final String[] required;

    MessageType(String... required) {
        this.required = required;
    }

    /** Field names that must be present for this type. */
    public String[] requiredFields() {
        return required.clone();
    }

    /** Parses a type name, throwing a protocol error for unknown names. */
    public static MessageType parse(String name) throws ProtocolException {
        try {
            return MessageType.valueOf(name);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ProtocolException("unknown message type: " + name);
        }
    }
}
