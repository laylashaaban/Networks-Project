package chat.protocol;

/**
 * Thrown when a client sends something that breaks the application-layer rules
 * (bad syntax, missing field, unknown type, not allowed, ...).
 *
 * <p>A ProtocolException never closes the connection: the server answers with an
 * ERROR message and keeps serving the client.
 */
public class ProtocolException extends Exception {
    private static final long serialVersionUID = 1L;

    public ProtocolException(String message) {
        super(message);
    }
}
