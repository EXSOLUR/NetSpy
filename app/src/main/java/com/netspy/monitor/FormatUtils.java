package com.netspy.monitor;

import java.util.Locale;

public class FormatUtils {
    public static String formatSpeed(long bytesPerSec) {
        if (bytesPerSec < 1024) {
            return bytesPerSec + " B/s";
        } else if (bytesPerSec < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024.0);
        } else {
            return String.format(Locale.US, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0));
        }
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        } else if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        } else if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
        } else {
            return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
    }

    public static String formatPerMin(long bytesPerMin) {
        if (bytesPerMin < 1024) {
            return bytesPerMin + " B/dk";
        } else if (bytesPerMin < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB/dk", bytesPerMin / 1024.0);
        } else {
            return String.format(Locale.US, "%.2f MB/dk", bytesPerMin / (1024.0 * 1024.0));
        }
    }
}
