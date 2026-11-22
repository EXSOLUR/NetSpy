package com.netspy.monitor;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;

public class RootStatsReader {
    private static final String END_MARKER = "__NETSPY_EOF__";

    private Process suProcess;
    private DataOutputStream stdin;
    private BufferedReader stdout;

    public static class UidBytes {
        public final long rx;
        public final long tx;

        public UidBytes(long rx, long tx) {
            this.rx = rx;
            this.tx = tx;
        }
    }

    public synchronized boolean open() {
        close();
        try {
            suProcess = Runtime.getRuntime().exec("su");
            stdin = new DataOutputStream(suProcess.getOutputStream());
            stdout = new BufferedReader(new InputStreamReader(suProcess.getInputStream()));
            stdin.writeBytes("echo __READY__\n");
            stdin.flush();
            String line;
            while ((line = stdout.readLine()) != null) {
                if (line.contains("__READY__")) {
                    return true;
                }
            }
        } catch (Exception e) {
            close();
        }
        return false;
    }

    public synchronized Map<Integer, UidBytes> readStats() {
        Map<Integer, UidBytes> appMap = new HashMap<>();
        if (suProcess == null || stdin == null || stdout == null) {
            if (!open()) {
                return null;
            }
        }
        try {
            stdin.writeBytes("dumpsys netstats; echo " + END_MARKER + "\n");
            stdin.flush();

            boolean inAppMap = false;
            boolean seenData = false;
            String line;
            while ((line = stdout.readLine()) != null) {
                if (line.equals(END_MARKER)) {
                    break;
                }
                String trimmed = line.trim();
                if (!inAppMap) {
                    if (trimmed.equals("mAppUidStatsMap:")) {
                        inAppMap = true;
                        seenData = false;
                    }
                    continue;
                }

                if (trimmed.isEmpty()) {
                    if (seenData) {
                        inAppMap = false;
                    }
                    continue;
                }

                if (trimmed.startsWith("uid ")) {
                    continue;
                }

                String[] parts = trimmed.split("\\s+");
                if (parts.length >= 5 && isDigits(parts[0])) {
                    try {
                        int uid = Integer.parseInt(parts[0]);
                        long rx = Long.parseLong(parts[1]);
                        long tx = Long.parseLong(parts[3]);
                        UidBytes existing = appMap.get(uid);
                        if (existing != null) {
                            appMap.put(uid, new UidBytes(Math.max(existing.rx, rx), Math.max(existing.tx, tx)));
                        } else {
                            appMap.put(uid, new UidBytes(rx, tx));
                        }
                        seenData = true;
                    } catch (NumberFormatException ignored) {
                    }
                } else if (seenData) {
                    inAppMap = false;
                }
            }
            return appMap;
        } catch (Exception e) {
            close();
            return null;
        }
    }

    private boolean isDigits(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    public synchronized void close() {
        try {
            if (stdin != null) {
                stdin.writeBytes("exit\n");
                stdin.flush();
                stdin.close();
            }
        } catch (Exception ignored) {}
        try {
            if (stdout != null) stdout.close();
        } catch (Exception ignored) {}
        try {
            if (suProcess != null) suProcess.destroy();
        } catch (Exception ignored) {}
        stdin = null;
        stdout = null;
        suProcess = null;
    }
}
