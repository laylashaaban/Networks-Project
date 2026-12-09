package chat.protocol;

public enum MessageType {
    // client -> server
    HELLO(Message.USER),
    MSG(Message.ID, Message.CHAT),
    GROUP_CREATE(Message.CHAT, Message.MEMBERS),
    GROUP_ADD(Message.CHAT, Message.MEMBERS),
    GROUP_LEAVE(Message.CHAT),
    PING,
    // server -> client
    WELCOME(Message.USER, Message.SID),
    ACK(Message.ID, Message.SEQ),
    SYNC_DONE(Message.SEQ),
    PRESENCE(Message.USERS, Message.ONLINE),
    GROUP_INFO(Message.CHAT, Message.MEMBERS),
    PONG,
    ERROR(Message.ERROR);

    private final String[] required;

    MessageType(String... required) {
        this.required = required;
    }

    public String[] requiredFields() {
        return required.clone();
    }

    public static MessageType parse(String name) throws ProtocolException {
        try {
            return MessageType.valueOf(name);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ProtocolException("unknown message type: " + name);
        }
    }
}
