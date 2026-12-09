package chat.core;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public final class Log {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static volatile boolean quiet = false;

    private Log() {
    }

    public static void setQuiet(boolean q) {
        quiet = q;
    }

    public static void info(String msg) {
        if (!quiet) System.out.println(LocalTime.now().format(TIME) + "  " + msg);
    }

    public static void warn(String msg) {
        if (!quiet) System.out.println(LocalTime.now().format(TIME) + "  [warn] " + msg);
    }
}
