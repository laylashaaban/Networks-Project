package chat.tools;

import chat.protocol.Message;
import chat.protocol.MessageType;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;


public abstract class BotClient implements AutoCloseable {

    protected final String user;
    private final LinkedBlockingQueue<Message> inbox = new LinkedBlockingQueue<>();
    private final List<Consumer<Message>> listeners = new CopyOnWriteArrayList<>();
    protected volatile String sid;

    protected BotClient(String user) {
        this.user = user;
    }

    public String user() {
        return user;
    }

    
    public abstract void connect(long lastSeq) throws Exception;

    
    public abstract void send(Message m) throws Exception;

    
    public abstract void kill();

    @Override
    public abstract void close();

    
    protected void received(Message m) {
        if (m.type() == MessageType.WELCOME) sid = m.get(Message.SID);
        for (Consumer<Message> l : listeners) l.accept(m);
        inbox.add(m);
    }

    public void onMessage(Consumer<Message> listener) {
        listeners.add(listener);
    }

    
    public Message await(Predicate<Message> condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) return null;
            Message m = inbox.poll(left, TimeUnit.MILLISECONDS);
            if (m == null) return null;
            if (condition.test(m)) return m;
        }
    }

    public Message await(MessageType type, long timeoutMs) throws InterruptedException {
        return await(m -> m.type() == type, timeoutMs);
    }

    
    public void clearInbox() {
        inbox.clear();
    }

    protected Message hello(long lastSeq) {
        return new Message(MessageType.HELLO).set(Message.USER, user).set(Message.LAST_SEQ, lastSeq);
    }
}
