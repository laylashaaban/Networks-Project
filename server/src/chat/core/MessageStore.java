package chat.core;

import chat.protocol.Message;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;


final class MessageStore {

    private final List<Message> log = new ArrayList<>();          
    private final Map<String, Long> seqByClientId = new HashMap<>();

    long lastSeq() {
        return log.size();
    }

    long nextSeq() {
        return log.size() + 1L;
    }

    Long findDuplicate(String sender, String clientId) {
        return seqByClientId.get(sender + "/" + clientId);
    }

    long append(Message m, String sender, String clientId) {
        long seq = nextSeq();
        m.set(Message.SEQ, seq);
        log.add(m);
        if (clientId != null) seqByClientId.put(sender + "/" + clientId, seq);
        return seq;
    }

    List<Message> after(long afterSeq) {
        int from = (int) Math.max(0, Math.min(afterSeq, log.size()));
        return new ArrayList<>(log.subList(from, log.size()));
    }

    int size() {
        return log.size();
    }
}
