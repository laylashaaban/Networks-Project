package chat.core;

import chat.protocol.Message;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The server's message log (kept in memory while the server runs).
 *
 * <ul>
 *   <li>Every chat message gets the next global <b>sequence number</b> (1, 2, 3...).
 *       Clients remember the highest seq they have; on reconnect they send it in HELLO
 *       and the server replays everything after it (offline sync).</li>
 *   <li>Every message also remembers its <b>client id</b> (sender + id chosen by the phone).
 *       If a phone re-sends a message (because it never got the ACK), the store finds
 *       the original and the message is NOT stored or delivered twice (no duplication).</li>
 * </ul>
 *
 * <p>Not thread-safe on its own: only used inside the synchronized {@link ChatService}.
 */
final class MessageStore {

    private final List<Message> log = new ArrayList<>();          // index = seq - 1
    private final Map<String, Long> seqByClientId = new HashMap<>();

    /** Highest sequence number stored so far (0 if empty). */
    long lastSeq() {
        return log.size();
    }

    /** Sequence number the next appended message will get. */
    long nextSeq() {
        return log.size() + 1L;
    }

    /** Seq of an already stored message with this client id, or null if it is new. */
    Long findDuplicate(String sender, String clientId) {
        return seqByClientId.get(sender + "/" + clientId);
    }

    /** Stores a message, giving it the next seq. Returns that seq. */
    long append(Message m, String sender, String clientId) {
        long seq = nextSeq();
        m.set(Message.SEQ, seq);
        log.add(m);
        if (clientId != null) seqByClientId.put(sender + "/" + clientId, seq);
        return seq;
    }

    /** All messages with seq greater than {@code afterSeq}, oldest first. */
    List<Message> after(long afterSeq) {
        int from = (int) Math.max(0, Math.min(afterSeq, log.size()));
        return new ArrayList<>(log.subList(from, log.size()));
    }

    int size() {
        return log.size();
    }
}
