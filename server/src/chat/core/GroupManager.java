package chat.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;


final class GroupManager {

    static final class Group {
        final String id;
        final String creator;
        final Map<String, Long> memberSince = new LinkedHashMap<>();

        Group(String id, String creator) {
            this.id = id;
            this.creator = creator;
        }

        List<String> members() {
            return new ArrayList<>(memberSince.keySet());
        }
    }

    private final Map<String, Group> groups = new HashMap<>();

    boolean exists(String groupId) {
        return groups.containsKey(groupId);
    }

    Group get(String groupId) {
        return groups.get(groupId);
    }

    Group create(String groupId, String creator, Collection<String> members, long sinceSeq) {
        Group g = new Group(groupId, creator);
        g.memberSince.put(creator, sinceSeq);
        for (String m : members) g.memberSince.putIfAbsent(m, sinceSeq);
        groups.put(groupId, g);
        return g;
    }

    List<String> add(Group g, Collection<String> users, long sinceSeq) {
        List<String> added = new ArrayList<>();
        for (String u : users) {
            if (g.memberSince.putIfAbsent(u, sinceSeq) == null) added.add(u);
        }
        return added;
    }

    void remove(Group g, String user) {
        g.memberSince.remove(user);
        if (g.memberSince.isEmpty()) groups.remove(g.id);
    }

    boolean isMember(String groupId, String user) {
        Group g = groups.get(groupId);
        return g != null && g.memberSince.containsKey(user);
    }

    boolean canSee(String groupId, String user, long seq) {
        Group g = groups.get(groupId);
        if (g == null) return false;
        Long since = g.memberSince.get(user);
        return since != null && seq >= since;
    }

    List<Group> groupsOf(String user) {
        List<Group> out = new ArrayList<>();
        for (Group g : groups.values()) {
            if (g.memberSince.containsKey(user)) out.add(g);
        }
        return out;
    }

    int count() {
        return groups.size();
    }

    Set<String> ids() {
        return groups.keySet();
    }
}
