package com.netspy.monitor;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

public class DebugLog {
    private static final int MAX_LINES = 250;
    private static final LinkedList<String> LINES = new LinkedList<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    public static synchronized void add(String tag, String msg) {
        String entry = "[" + FMT.format(new Date()) + "] [" + tag + "] " + msg;
        LINES.addFirst(entry);
        while (LINES.size() > MAX_LINES) {
            LINES.removeLast();
        }
    }

    public static synchronized List<String> snapshot() {
        return new ArrayList<>(LINES);
    }

    public static synchronized String dumpAll() {
        StringBuilder sb = new StringBuilder();
        for (int i = LINES.size() - 1; i >= 0; i--) {
            sb.append(LINES.get(i)).append("\n");
        }
        return sb.toString();
    }

    public static synchronized void clear() {
        LINES.clear();
    }
}
