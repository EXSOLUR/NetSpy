package com.netspy.monitor;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

public class DebugLog {
    private static final int MAX_LINES = 350;
    private static final LinkedList<String> LINES = new LinkedList<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private static final SimpleDateFormat FILE_FMT = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);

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

    public static String exportToDownloads(Context ctx) {
        String fileName = "NetSpy_v4_" + FILE_FMT.format(new Date()) + ".log";
        String content = dumpAll();
        if (content.isEmpty()) {
            content = "Log kaydi bos.\n";
        }
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);

            ContentResolver resolver = ctx.getContentResolver();
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return null;

            try (OutputStream os = resolver.openOutputStream(uri)) {
                if (os == null) return null;
                os.write(content.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            add("LOG", "Download klasorune kaydedildi: " + fileName);
            return fileName;
        } catch (Exception e) {
            add("LOG", "Kaydetme hatasi: " + e.getMessage());
            return null;
        }
    }
}
