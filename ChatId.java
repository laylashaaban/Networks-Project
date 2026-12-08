package chat.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

public final class ChatId {

    private static final Pattern USER = Pattern.compile("[A-Za-z0-9_-]{1,20}");
    private static final Pattern GROUP = Pattern.compile("[A-Za-z0-9_-]{1,24}");

    public static final String DM_PREFIX = "dm:";
    public static final String GROUP_PREFIX = "g:";
   
    public static final String SYSTEM_USER = "*";

    private ChatId() {
    }

    public static boolean isValidUser(String name) {
        return name != null && USER.matcher(name).matches();
    }

    public static void requireUser(String name) throws ProtocolException {
        if (!isValidUser(name)) {
            throw new ProtocolException("invalid user name '" + name + "' (1-20 letters, digits, _ or -)");
        }
    }

    public static boolean isGroup(String chat) {
        return chat != null && chat.startsWith(GROUP_PREFIX);
    }

    public static boolean isDirect(String chat) {
        return chat != null && chat.startsWith(DM_PREFIX);
    }

    public static void requireGroupId(String chat) throws ProtocolException {
        if (!isGroup(chat) || !GROUP.matcher(chat.substring(GROUP_PREFIX.length())).matches()) {
            throw new ProtocolException("invalid group id '" + chat + "' (expected g:<name>)");
        }
    }

    public static String direct(String a, String b) {
        return a.compareTo(b) <= 0 ? DM_PREFIX + a + "," + b : DM_PREFIX + b + "," + a;
    }

    public static List<String> directMembers(String chat) throws ProtocolException {
        if (!isDirect(chat)) throw new ProtocolException("not a direct chat id: " + chat);
        String[] parts = chat.substring(DM_PREFIX.length()).split(",", -1);
        if (parts.length != 2 || !isValidUser(parts[0]) || !isValidUser(parts[1])) {
            throw new ProtocolException("invalid direct chat id '" + chat + "' (expected dm:<user1>,<user2>)");
        }
        if (!chat.equals(direct(parts[0], parts[1]))) {
            throw new ProtocolException("direct chat id must list names in sorted order: " + direct(parts[0], parts[1]));
        }
        if (parts[0].equals(parts[1])) return Collections.singletonList(parts[0]);
        List<String> members = new ArrayList<>(2);
        members.add(parts[0]);
        members.add(parts[1]);
        return members;
    }
}
