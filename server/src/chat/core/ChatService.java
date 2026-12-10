package chat.core;

import chat.protocol.ChatId;
import chat.protocol.Message;
import chat.protocol.MessageType;
import chat.protocol.ProtocolException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The heart of the server: application-layer logic that does not care which
 * protocol or socket a message came from.
 *
 * <p>Responsibilities:
 * <ul>
 *   <li>sessions: who is online, on how many devices (HELLO / disconnect)</li>
 *   <li>routing: deliver each MSG to every online device of every chat member</li>
 *   <li>reliability: global sequence numbers, ACKs, de-duplication, offline sync</li>
 *   <li>group chat: create / add / leave, membership checks</li>
 * </ul>
 *
 * <p>Thread safety: all public methods are {@code synchronized}. They are fast (they only
 * update memory and put messages into per-session queues), so one lock keeps the
 * ordering simple: every client sees messages in the same seq order.
 */
public final class ChatService {

    private final Metrics metrics;
    private final MessageStore store = new MessageStore();
    private final GroupManager groups = new GroupManager();
    /** Random id of this server run. If it changes, clients know their old seq numbers are meaningless. */
    private final String epoch = UUID.randomUUID().toString().substring(0, 8);

    private final Map<String, Set<Session>> devicesByUser = new HashMap<>();
    private final Map<String, Session> sessionsById = new HashMap<>();
    private final Set<String> knownUsers = new TreeSet<>();

    public ChatService(Metrics metrics) {
        this.metrics = metrics;
    }

    public String epoch() {
        return epoch;
    }

    public synchronized long lastSeq() {
        return store.lastSeq();
    }

    /** Finds a session by id (the HTTP protocol identifies the sender this way). */
    public synchronized Session findSession(String sid) {
        return sid == null ? null : sessionsById.get(sid);
    }

    // =====================================================================
    //  Entry point: one decoded message from one session
    // =====================================================================

    public synchronized void handle(Session s, Message m) {
        long start = System.nanoTime();
        try {
            m.validate();
            if (m.type() != MessageType.HELLO && s.user() == null) {
                throw new ProtocolException("send HELLO first");
            }
            switch (m.type()) {
                case HELLO -> hello(s, m);
                case MSG -> chatMessage(s, m);
                case GROUP_CREATE -> createGroup(s, m);
                case GROUP_ADD -> addToGroup(s, m);
                case GROUP_LEAVE -> leaveGroup(s, m);
                case PING -> s.deliver(new Message(MessageType.PONG)); // keep-alive, answered at once
                default -> throw new ProtocolException("clients may not send " + m.type());
            }
        } catch (ProtocolException e) {
            metrics.protocolError();
            Log.warn("protocol error from " + s + ": " + e.getMessage());
            s.deliver(error(e.getMessage(), m.get(Message.ID)));
        } finally {
            metrics.processing(System.nanoTime() - start);
        }
    }

    /** Reports a message that could not even be decoded. */
    public synchronized void reportBadInput(Session s, String reason) {
        metrics.protocolError();
        Log.warn("bad input from " + s + ": " + reason);
        s.deliver(error(reason, null));
    }

    // =====================================================================
    //  Connect / disconnect
    // =====================================================================

    /**
     * HELLO: binds the session to a user, then sends (in this order)
     * WELCOME, GROUP_INFO for each group, every missed message (offline sync), SYNC_DONE.
     */
    private void hello(Session s, Message m) throws ProtocolException {
        if (s.user() != null) throw new ProtocolException("HELLO already received on this connection");
        String user = m.get(Message.USER);
        ChatId.requireUser(user);

        s.user(user);
        devicesByUser.computeIfAbsent(user, u -> new LinkedHashSet<>()).add(s);
        sessionsById.put(s.id(), s);
        knownUsers.add(user);

        // If the client's last known seq is from a different server run (server restarted),
        // its seq numbers mean nothing here: replay everything and tell it to reset.
        long lastSeq = Math.max(0, m.getLong(Message.LAST_SEQ, 0));
        String clientEpoch = m.get(Message.EPOCH);
        boolean reset = clientEpoch != null && !clientEpoch.isEmpty() && !clientEpoch.equals(epoch);
        if (reset || lastSeq > store.lastSeq()) {
            reset = true;
            lastSeq = 0;
        }

        s.deliver(new Message(MessageType.WELCOME)
                .set(Message.USER, user)
                .set(Message.SID, s.id())
                .set(Message.EPOCH, epoch)
                .set(Message.SEQ, store.lastSeq())
                .set(Message.RESET, reset));

        for (GroupManager.Group g : groups.groupsOf(user)) {
            s.deliver(groupInfo(g));
        }

        // ---- offline sync: everything this user is allowed to see and has not seen yet ----
        int replayed = 0;
        for (Message old : store.after(lastSeq)) {
            if (canSee(user, old)) {
                s.deliver(old);
                replayed++;
            }
        }
        metrics.replayed(replayed);
        s.deliver(new Message(MessageType.SYNC_DONE)
                .set(Message.SEQ, store.lastSeq())
                .set(Message.COUNT, replayed));

        Log.info("+ " + s + " connected (replayed " + replayed + " messages after seq " + lastSeq + ")");
        broadcastPresence();
    }

    /** Called by the transport when a connection ends, cleanly or not. Never throws. */
    public synchronized void disconnect(Session s) {
        if (sessionsById.remove(s.id()) == null) return; // never said HELLO, or already removed
        String user = s.user();
        Set<Session> devices = devicesByUser.get(user);
        if (devices != null) {
            devices.remove(s);
            if (devices.isEmpty()) devicesByUser.remove(user);
        }
        Log.info("- " + s + " disconnected");
        broadcastPresence();
    }

    // =====================================================================
    //  Chat messages
    // =====================================================================

    /**
     * MSG: check membership, drop duplicates, give it a seq, store it, ACK the sender,
     * deliver it to every online device of every member (including the sender's other devices).
     */
    private void chatMessage(Session s, Message m) throws ProtocolException {
        String user = s.user();
        String chat = m.get(Message.CHAT);
        String clientId = m.get(Message.ID);
        if (clientId.isEmpty() || clientId.length() > 64) throw new ProtocolException("bad message id");
        List<String> members = membersForSending(user, chat);

        // ---- no duplication: the same (sender, id) is only ever stored once ----
        Long existing = store.findDuplicate(user, clientId);
        if (existing != null) {
            metrics.duplicate();
            s.deliver(ack(clientId, existing));
            return;
        }

        // Build the stored copy from scratch: "from" and "ts" are set by the server, never trusted.
        Message stored = new Message(MessageType.MSG)
                .set(Message.ID, clientId)
                .set(Message.CHAT, chat)
                .set(Message.FROM, user)
                .set(Message.TS, System.currentTimeMillis())
                .set(Message.ENC, m.getBool(Message.ENC))
                .set(Message.CLIENT_TS, m.get(Message.CLIENT_TS))
                .body(m.body());
        long seq = store.append(stored, user, clientId);

        Log.info("MSG #" + seq + " " + user + " -> " + chat + (stored.getBool(Message.ENC) ? " [encrypted]" : "")
                + " body: " + preview(m.body()));   // the server only ever sees what the phone sent
        s.deliver(ack(clientId, seq));        // server receipt: the sender can stop retrying
        int copies = deliverTo(members, stored);
        metrics.chatMessage(copies);
    }

    /** Members of a chat, checking that the sender is allowed to write to it. */
    private List<String> membersForSending(String user, String chat) throws ProtocolException {
        if (ChatId.isDirect(chat)) {
            List<String> members = ChatId.directMembers(chat);
            if (!members.contains(user)) throw new ProtocolException("you are not part of " + chat);
            return members;
        }
        if (ChatId.isGroup(chat)) {
            ChatId.requireGroupId(chat);
            if (!groups.isMember(chat, user)) throw new ProtocolException("you are not a member of " + chat);
            return groups.get(chat).members();
        }
        throw new ProtocolException("unknown chat id '" + chat + "' (use dm:a,b or g:name)");
    }

    /** May this user see this stored message? (used by offline sync) */
    private boolean canSee(String user, Message m) {
        String chat = m.get(Message.CHAT);
        long seq = m.getLong(Message.SEQ, 0);
        if (ChatId.isGroup(chat)) return groups.canSee(chat, user, seq);
        try {
            return ChatId.directMembers(chat).contains(user);
        } catch (ProtocolException e) {
            return false;
        }
    }

    /** Puts the message in the queue of every online device of these users. Returns number of copies. */
    private int deliverTo(Collection<String> users, Message m) {
        int copies = 0;
        for (String u : users) {
            Set<Session> devices = devicesByUser.get(u);
            if (devices == null) continue; // offline: will get it from the store when reconnecting
            for (Session d : new ArrayList<>(devices)) {
                d.deliver(m);
                copies++;
            }
        }
        return copies;
    }

    // =====================================================================
    //  Group chat (additional feature #1)
    // =====================================================================

    private void createGroup(Session s, Message m) throws ProtocolException {
        String user = s.user();
        String chat = m.get(Message.CHAT);
        ChatId.requireGroupId(chat);
        if (groups.exists(chat)) throw new ProtocolException("group " + chat + " already exists");
        List<String> invited = validUsers(m.getList(Message.MEMBERS));

        // members join "now": they see the system message below and everything after it
        GroupManager.Group g = groups.create(chat, user, invited, store.nextSeq());
        invited.remove(user);
        knownUsers.addAll(invited);
        String text = invited.isEmpty()
                ? user + " created the group"
                : user + " created the group with " + String.join(", ", invited);
        Log.info("group " + chat + " created by " + user + " " + g.members());
        announce(g, text);
        broadcastPresence();
    }

    private void addToGroup(Session s, Message m) throws ProtocolException {
        String user = s.user();
        String chat = m.get(Message.CHAT);
        ChatId.requireGroupId(chat);
        if (!groups.isMember(chat, user)) throw new ProtocolException("you are not a member of " + chat);
        GroupManager.Group g = groups.get(chat);
        List<String> added = groups.add(g, validUsers(m.getList(Message.MEMBERS)), store.nextSeq());
        if (added.isEmpty()) throw new ProtocolException("everyone listed is already a member");
        knownUsers.addAll(added);
        Log.info("group " + chat + ": " + user + " added " + added);
        announce(g, user + " added " + String.join(", ", added));
        broadcastPresence();
    }

    private void leaveGroup(Session s, Message m) throws ProtocolException {
        String user = s.user();
        String chat = m.get(Message.CHAT);
        ChatId.requireGroupId(chat);
        if (!groups.isMember(chat, user)) throw new ProtocolException("you are not a member of " + chat);
        GroupManager.Group g = groups.get(chat);
        groups.remove(g, user);
        Log.info("group " + chat + ": " + user + " left");
        // tell the leaver's devices (their member list no longer contains them -> client removes the group)
        deliverTo(List.of(user), groupInfo(g));
        if (groups.exists(chat)) announce(g, user + " left the group");
    }

    /**
     * Stores a system message ("alice added bob") in the group, so it is synced like any
     * other message, and sends the new member list to every member.
     */
    private void announce(GroupManager.Group g, String text) {
        Message info = groupInfo(g);
        deliverTo(g.members(), info);
        Message notice = new Message(MessageType.MSG)
                .set(Message.ID, "sys-" + UUID.randomUUID().toString().substring(0, 8))
                .set(Message.CHAT, g.id)
                .set(Message.FROM, ChatId.SYSTEM_USER)
                .set(Message.TS, System.currentTimeMillis())
                .set(Message.ENC, false)
                .body(text);
        store.append(notice, ChatId.SYSTEM_USER, null);
        deliverTo(g.members(), notice);
    }

    private Message groupInfo(GroupManager.Group g) {
        return new Message(MessageType.GROUP_INFO)
                .set(Message.CHAT, g.id)
                .set("creator", g.creator)
                .setList(Message.MEMBERS, g.members());
    }

    private static List<String> validUsers(List<String> names) throws ProtocolException {
        List<String> out = new ArrayList<>();
        for (String n : names) {
            ChatId.requireUser(n);
            if (!out.contains(n)) out.add(n);
        }
        if (out.size() > 50) throw new ProtocolException("too many members (max 50)");
        return out;
    }

    // =====================================================================
    //  Helpers
    // =====================================================================

    private void broadcastPresence() {
        Message p = new Message(MessageType.PRESENCE)
                .setList(Message.USERS, knownUsers)
                .setList(Message.ONLINE, new TreeSet<>(devicesByUser.keySet()));
        for (Session s : sessionsById.values()) s.deliver(p);
    }

    /** First 80 characters of a body, on one line, for the server log. */
    private static String preview(String body) {
        String oneLine = body.replace("\n", "\\n").replace("\r", "\\r");
        return oneLine.length() > 80 ? oneLine.substring(0, 80) + "..." : oneLine;
    }

    private static Message ack(String clientId, long seq) {
        return new Message(MessageType.ACK).set(Message.ID, clientId).set(Message.SEQ, seq);
    }

    private static Message error(String text, String ref) {
        return new Message(MessageType.ERROR).set(Message.ERROR, text).set(Message.REF, ref);
    }

    /** Numbers for the metrics dashboard. */
    public synchronized Map<String, Object> snapshot() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("epoch", epoch);
        m.put("onlineUsers", new TreeSet<>(devicesByUser.keySet()));
        m.put("knownUsers", knownUsers.size());
        m.put("groups", groups.count());
        m.put("storedMessages", store.size());
        List<Object> sessions = new ArrayList<>();
        for (Session s : sessionsById.values()) {
            Map<String, Object> d = new java.util.LinkedHashMap<>();
            d.put("user", s.user());
            d.put("protocol", s.protocol());
            d.put("address", s.remoteAddress());
            sessions.add(d);
        }
        m.put("sessions", sessions);
        return m;
    }
}
