package chat.protocol;

public interface Codec {
    String name();
    String encode(Message message);
    Message decode(String wire) throws ProtocolException;
}
