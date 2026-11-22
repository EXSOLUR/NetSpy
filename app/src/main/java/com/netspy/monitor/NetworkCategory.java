package com.netspy.monitor;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

public class NetworkCategory {
    public static final String TOTAL = "TOTAL";
    public static final String MOBILE = "MOBILE";
    public static final String WIFI = "WIFI";
    public static final String VPN = "VPN";
    public static final String MOBILE_VPN = "MOBILE_VPN";
    public static final String WIFI_VPN = "WIFI_VPN";
    public static final String BLUETOOTH = "BLUETOOTH";
    public static final String WIRED = "WIRED";

    public static final String[] ALL = {
            MOBILE, WIFI, VPN, MOBILE_VPN, WIFI_VPN, BLUETOOTH, WIRED
    };

    public static String label(String cat) {
        switch (cat) {
            case TOTAL: return "Toplam (Tüm Ağlar)";
            case MOBILE: return "Mobil Veri";
            case WIFI: return "Wi-Fi";
            case VPN: return "VPN";
            case MOBILE_VPN: return "Mobil VPN";
            case WIFI_VPN: return "Wi-Fi VPN";
            case BLUETOOTH: return "Bluetooth";
            case WIRED: return "Kablolu";
            default: return cat;
        }
    }

    public static String shortLabel(String cat) {
        switch (cat) {
            case MOBILE: return "Mobil";
            case WIFI: return "Wi-Fi";
            case VPN: return "VPN";
            case MOBILE_VPN: return "Mobil VPN";
            case WIFI_VPN: return "Wi-Fi VPN";
            case BLUETOOTH: return "Bluetooth";
            case WIRED: return "Kablolu";
            default: return cat;
        }
    }

    public static class ActiveState {
        public final List<String> categories;
        public final String displayLabel;
        public final boolean hasVpn;
        public final boolean hasWifi;
        public final boolean hasMobile;

        public ActiveState(List<String> categories, String displayLabel, boolean hasVpn, boolean hasWifi, boolean hasMobile) {
            this.categories = categories;
            this.displayLabel = displayLabel;
            this.hasVpn = hasVpn;
            this.hasWifi = hasWifi;
            this.hasMobile = hasMobile;
        }
    }

    public static ActiveState detect(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        List<String> cats = new ArrayList<>();
        if (cm == null) {
            return new ActiveState(cats, "Bağlantı Yok", false, false, false);
        }

        boolean hasVpn = false;
        boolean hasWifi = false;
        boolean hasMobile = false;
        boolean hasBt = false;
        boolean hasWired = false;

        try {
            Network activeNet = cm.getActiveNetwork();
            if (activeNet != null) {
                NetworkCapabilities cap = cm.getNetworkCapabilities(activeNet);
                if (cap != null) {
                    if (cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) hasVpn = true;
                    if (cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) hasWifi = true;
                    if (cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) hasMobile = true;
                    if (cap.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) hasBt = true;
                    if (cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) hasWired = true;
                    if (Build.VERSION.SDK_INT >= 31 && cap.hasTransport(NetworkCapabilities.TRANSPORT_USB)) {
                        hasWired = true;
                    }
                }
            }

            Network[] all = cm.getAllNetworks();
            if (all != null) {
                for (Network n : all) {
                    NetworkCapabilities cap = cm.getNetworkCapabilities(n);
                    if (cap == null) continue;
                    boolean internet = cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                    if (cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        hasVpn = true;
                    } else if (internet) {
                        if (cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) hasWifi = true;
                        if (cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) hasMobile = true;
                        if (cap.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) hasBt = true;
                        if (cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) hasWired = true;
                        if (Build.VERSION.SDK_INT >= 31 && cap.hasTransport(NetworkCapabilities.TRANSPORT_USB)) {
                            hasWired = true;
                        }
                    }
                }
            }
        } catch (Exception e) {
            DebugLog.err("NET", "Ag tespiti hatasi", e);
        }

        StringBuilder label = new StringBuilder();
        if (hasWired) {
            cats.add(WIRED);
            label.append("Kablolu");
        } else if (hasWifi) {
            cats.add(WIFI);
            label.append("Wi-Fi");
            if (hasVpn) cats.add(WIFI_VPN);
        } else if (hasMobile) {
            cats.add(MOBILE);
            label.append("Mobil Veri");
            if (hasVpn) cats.add(MOBILE_VPN);
        } else if (hasBt) {
            cats.add(BLUETOOTH);
            label.append("Bluetooth");
        }

        if (hasVpn) {
            cats.add(VPN);
            if (label.length() > 0) label.append(" + VPN");
            else label.append("VPN");
        }

        if (!cats.isEmpty()) cats.add(TOTAL);
        if (label.length() == 0) label.append("Bağlantı Yok");

        return new ActiveState(cats, label.toString(), hasVpn, hasWifi, hasMobile);
    }
}
