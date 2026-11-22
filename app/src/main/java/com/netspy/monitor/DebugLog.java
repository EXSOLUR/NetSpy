package com.netspy.monitor;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

public class DebugLog {
    private static final int MAX_LINES = 500;
    private static final LinkedList<String> LINES = new LinkedList<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final SimpleDateFormat FILE_FMT = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
    private static boolean crashHandlerInstalled = false;

    public static synchronized void installCrashHandler() {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            err("CRASH", "Yakalanmayan hata (" + thread.getName() + ")", throwable);
            if (prev != null) prev.uncaughtException(thread, throwable);
        });
    }

    public static synchronized void add(String tag, String msg) {
        String entry = "[" + FMT.format(new Date()) + "] [" + tag + "] " + msg;
        LINES.addFirst(entry);
        while (LINES.size() > MAX_LINES) {
            LINES.removeLast();
        }
    }

    public static synchronized void warn(String tag, String msg) {
        add("WARN/" + tag, msg);
    }

    public static synchronized void err(String tag, String msg, Throwable t) {
        String detail = msg;
        if (t != null) {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            String trace = sw.toString();
            String[] traceLines = trace.split("\n");
            StringBuilder shortTrace = new StringBuilder();
            int limit = Math.min(4, traceLines.length);
            for (int i = 0; i < limit; i++) {
                shortTrace.append(" | ").append(traceLines[i].trim());
            }
            detail = msg + " -> " + t.getClass().getSimpleName() + ": " + t.getMessage() + shortTrace;
        }
        add("ERR/" + tag, detail);
    }

    public static synchronized List<String> snapshot() {
        return new ArrayList<>(LINES);
    }

    public static synchronized String dumpAll() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== NetSpy v5.0 Gelistirici & Hata Logu ===\n");
        sb.append("Cihaz: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                .append(" | Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("===========================================\n");
        for (int i = LINES.size() - 1; i >= 0; i--) {
            sb.append(LINES.get(i)).append("\n");
        }
        return sb.toString();
    }

    public static synchronized void clear() {
        LINES.clear();
        add("LOG", "Log gecmisi kullanici tarafindan temizlendi");
    }

    public static String exportToDownloads(Context ctx) {
        String fileName = "NetSpy_v5_" + FILE_FMT.format(new Date()) + ".log";
        String content = dumpAll();
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);

            ContentResolver resolver = ctx.getContentResolver();
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                warn("LOG", "MediaStore URI null dondu");
                return null;
            }

            try (OutputStream os = resolver.openOutputStream(uri)) {
                if (os == null) return null;
                os.write(content.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            add("LOG", "Download klasorune kaydedildi: " + fileName);
            return fileName;
        } catch (Exception e) {
            err("LOG", "Download klasorune yazma hatasi", e);
            return null;
        }
    }
}
