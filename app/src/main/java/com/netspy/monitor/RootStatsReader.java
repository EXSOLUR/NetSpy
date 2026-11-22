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

    public static volatile int lastAppMapCount = 0;
    public static volatile int lastStatsABCount = 0;
    public static volatile long lastReadDurationMs = 0;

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
                    DebugLog.add("ROOT", "su shell basariyla acildi");
                    return true;
                }
            }
        } catch (Exception e) {
            DebugLog.add("ROOT", "su acma hatasi: " + e.getMessage());
            close();
        }
        return false;
    }

    public synchronized Map<Integer, UidBytes> readStats() {
        long t0 = System.currentTimeMillis();
        Map<Integer, UidBytes> appMap = new HashMap<>();
        Map<Integer, long[]> abMap = new HashMap<>();

        if (suProcess == null || stdin == null || stdout == null) {
            if (!open()) {
                return null;
            }
        }
        try {
            stdin.writeBytes("dumpsys netstats; echo " + END_MARKER + "\n");
            stdin.flush();

            int section = 0; // 0=none, 1=mAppUidStatsMap, 2=mStatsMapA/B
            boolean seenData = false;
            String line;
            while ((line = stdout.readLine()) != null) {
                if (line.equals(END_MARKER)) {
                    break;
                }
                String trimmed = line.trim();

                if (trimmed.equals("mAppUidStatsMap:")) {
                    section = 1;
                    seenData = false;
                    continue;
                } else if (trimmed.equals("mStatsMapA:") || trimmed.equals("mStatsMapB:")) {
                    section = 2;
                    seenData = false;
                    continue;
                } else if (trimmed.endsWith(":") && !trimmed.contains(" ")) {
                    section = 0;
                    continue;
                }

                if (section == 0) continue;

                if (trimmed.isEmpty()) {
                    if (seenData) section = 0;
                    continue;
                }

                if (section == 1) {
                    if (trimmed.startsWith("uid ")) continue;
                    String[] parts = trimmed.split("\\s+");
                    if (parts.length >= 5 && isDigits(parts[0])) {
                        try {
                            int uid = Integer.parseInt(parts[0]);
                            long rx = Long.parseLong(parts[1]);
                            long tx = Long.parseLong(parts[3]);
                            appMap.put(uid, new UidBytes(rx, tx));
                            seenData = true;
                        } catch (NumberFormatException ignored) {}
                    } else if (seenData) {
                        section = 0;
                    }
                } else if (section == 2) {
                    // Format example: ifaceIndex ifaceName tag_hex uid_int cnt_set rxBytes rxPackets txBytes txPackets
                    // OR: ifaceIndex uid tag cnt_set rxBytes rxPackets txBytes txPackets
                    if (trimmed.startsWith("ifaceIndex")) continue;
                    String[] parts = trimmed.split("\\s+");
                    if (parts.length >= 9 && isDigits(parts[0]) && isDigits(parts[3])) {
                        // Only count untagged (0x0) rows to avoid double-counting tagged subsets
                        if (parts[2].equals("0x0") || parts[2].equals("0")) {
                            try {
                                int uid = Integer.parseInt(parts[3]);
                                long rx = Long.parseLong(parts[5]);
                                long tx = Long.parseLong(parts[7]);
                                long[] cur = abMap.get(uid);
                                if (cur == null) {
                                    cur = new long[]{0L, 0L};
                                    abMap.put(uid, cur);
                                }
                                cur[0] += rx;
                                cur[1] += tx;
                                seenData = true;
                            } catch (NumberFormatException ignored) {}
                        }
                    } else if (parts.length == 8 && isDigits(parts[0]) && isDigits(parts[1])) {
                        if (parts[2].equals("0x0") || parts[2].equals("0")) {
                            try {
                                int uid = Integer.parseInt(parts[1]);
                                long rx = Long.parseLong(parts[4]);
                                long tx = Long.parseLong(parts[6]);
                                long[] cur = abMap.get(uid);
                                if (cur == null) {
                                    cur = new long[]{0L, 0L};
                                    abMap.put(uid, cur);
                                }
                                cur[0] += rx;
                                cur[1] += tx;
                                seenData = true;
                            } catch (NumberFormatException ignored) {}
                        }
                    }
                }
            }

            lastAppMapCount = appMap.size();
            lastStatsABCount = abMap.size();
            lastReadDurationMs = System.currentTimeMillis() - t0;

            // Merge: prefer mAppUidStatsMap, but if a UID only exists in mStatsMapA/B or has larger delta, include it
            for (Map.Entry<Integer, long[]> e : abMap.entrySet()) {
                int uid = e.getKey();
                long abRx = e.getValue()[0];
                long abTx = e.getValue()[1];
                UidBytes existing = appMap.get(uid);
                if (existing == null) {
                    appMap.put(uid, new UidBytes(abRx, abTx));
                } else if (abRx > existing.rx || abTx > existing.tx) {
                    appMap.put(uid, new UidBytes(Math.max(existing.rx, abRx), Math.max(existing.tx, abTx)));
                }
            }

            return appMap;
        } catch (Exception e) {
            DebugLog.add("ROOT", "readStats hatasi: " + e.getMessage());
            close();
            return null;
        }
    }

    public synchronized String runRawDiagnostic() {
        StringBuilder sb = new StringBuilder();
        if (suProcess == null || stdin == null || stdout == null) {
            if (!open()) {
                return "Root yetkisi yok, ham teshis alinamadi.";
            }
        }
        try {
            String cmd = "echo '=== mAppUidStatsMap ==='; " +
                    "dumpsys netstats | grep -A 8 'mAppUidStatsMap:' | head -n 10; " +
                    "echo '=== mStatsMapA ==='; " +
                    "dumpsys netstats | grep -A 8 'mStatsMapA:' | head -n 10; " +
                    "echo '=== mStatsMapB ==='; " +
                    "dumpsys netstats | grep -A 8 'mStatsMapB:' | head -n 10; " +
                    "echo '=== TrafficStats/Proc ==='; " +
                    "ls -la /proc/net/xt_qtaguid/stats 2>&1; " +
                    "echo " + END_MARKER + "\n";
            stdin.writeBytes(cmd);
            stdin.flush();
            String line;
            while ((line = stdout.readLine()) != null) {
                if (line.equals(END_MARKER)) break;
                sb.append(line).append("\n");
            }
        } catch (Exception e) {
            sb.append("Hata: ").append(e.getMessage());
        }
        return sb.toString();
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
