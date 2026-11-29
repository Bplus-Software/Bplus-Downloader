package com.bplus.downloader;

import android.content.Context;
import android.content.SharedPreferences;

public class Prefs {
    private static final String NAME = "bplus_prefs";
    private static SharedPreferences p;

    public static synchronized void init(Context ctx) {
        if (p == null) p = ctx.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static int concurrent() { return p.getInt("concurrent", 3); }
    public static void concurrent(int v) { p.edit().putInt("concurrent", v).apply(); }

    public static int parts() { return p.getInt("parts", 8); }
    public static void parts(int v) { p.edit().putInt("parts", v).apply(); }

    public static boolean wifiOnly() { return p.getBoolean("wifi_only", false); }
    public static void wifiOnly(boolean v) { p.edit().putBoolean("wifi_only", v).apply(); }

    /** bytes per second, 0 = unlimited */
    public static long speedLimit() { return p.getLong("speed_limit", 0); }
    public static void speedLimit(long v) { p.edit().putLong("speed_limit", v).apply(); }

    public static boolean notifyProgress() { return p.getBoolean("notify", true); }
    public static void notifyProgress(boolean v) { p.edit().putBoolean("notify", v).apply(); }

    public static boolean adBlock() { return p.getBoolean("adblock", true); }
    public static void adBlock(boolean v) { p.edit().putBoolean("adblock", v).apply(); }

    public static boolean popupBlock() { return p.getBoolean("popupblock", true); }
    public static void popupBlock(boolean v) { p.edit().putBoolean("popupblock", v).apply(); }

    /** "", "ar" or "en"; empty = follow phone */
    public static String language() { return p.getString("language", ""); }
    public static void language(String v) { p.edit().putString("language", v).apply(); }

    public static boolean autoUpdate() { return p.getBoolean("auto_update", true); }
    public static void autoUpdate(boolean v) { p.edit().putBoolean("auto_update", v).apply(); }

    public static boolean saveHistory() { return p.getBoolean("save_history", true); }
    public static void saveHistory(boolean v) { p.edit().putBoolean("save_history", v).apply(); }

    public static boolean ytBlock() { return p.getBoolean("yt_block", true); }
    public static void ytBlock(boolean v) { p.edit().putBoolean("yt_block", v).apply(); }

    public static boolean restoreTabs() { return p.getBoolean("restore_tabs", true); }
    public static void restoreTabs(boolean v) { p.edit().putBoolean("restore_tabs", v).apply(); }

    /** Saved browser session: JSON array of tab URLs. */
    public static String sessionTabs() { return p.getString("session_tabs", "[]"); }
    public static void sessionTabs(String json) { p.edit().putString("session_tabs", json).apply(); }
    public static int sessionActive() { return p.getInt("session_active", 0); }
    public static void sessionActive(int v) { p.edit().putInt("session_active", v).apply(); }

    /** Hosts where blocking is paused by the user, sorted. */
    public static java.util.List<String> pausedSites() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, ?> e : p.getAll().entrySet()) {
            if (e.getKey().startsWith("adblock_off_") && Boolean.TRUE.equals(e.getValue())) {
                out.add(e.getKey().substring("adblock_off_".length()));
            }
        }
        java.util.Collections.sort(out);
        return out;
    }
    public static void resumeSite(String host) { p.edit().remove("adblock_off_" + host).apply(); }

    public static boolean adblockDisabledFor(String host) {
        return p.getBoolean("adblock_off_" + host, false);
    }
    public static void setAdblockDisabledFor(String host, boolean off) {
        p.edit().putBoolean("adblock_off_" + host, off).apply();
    }
}
