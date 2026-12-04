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

    public static boolean shieldTrackers() { return p.getBoolean("shield_trackers", true); }
    public static void shieldTrackers(boolean v) { p.edit().putBoolean("shield_trackers", v).apply(); }
    public static boolean shieldCookies() { return p.getBoolean("shield_cookies", true); }
    public static void shieldCookies(boolean v) { p.edit().putBoolean("shield_cookies", v).apply(); }
    public static boolean shieldMalware() { return p.getBoolean("shield_malware", true); }
    public static void shieldMalware(boolean v) { p.edit().putBoolean("shield_malware", v).apply(); }
    public static boolean listAr() { return p.getBoolean("list_ar", true); }
    public static void listAr(boolean v) { p.edit().putBoolean("list_ar", v).apply(); }
    public static boolean shieldAnnoy() { return p.getBoolean("shield_annoy", false); }
    public static void shieldAnnoy(boolean v) { p.edit().putBoolean("shield_annoy", v).apply(); }

    /** Scheduled start, minutes after midnight; -1 = off. */
    public static int schedMinutes() { return p.getInt("sched_min", -1); }
    public static void schedMinutes(int v) { p.edit().putInt("sched_min", v).apply(); }
    public static long schedDue() { return p.getLong("sched_due", 0); }
    public static void schedDue(long v) { p.edit().putLong("sched_due", v).apply(); }

    public static boolean torrentWifiOnly() { return p.getBoolean("torrent_wifi", true); }
    public static void torrentWifiOnly(boolean v) { p.edit().putBoolean("torrent_wifi", v).apply(); }
    public static boolean torrentSeed() { return p.getBoolean("torrent_seed", false); }
    public static void torrentSeed(boolean v) { p.edit().putBoolean("torrent_seed", v).apply(); }
    public static boolean torrentDht() { return p.getBoolean("torrent_dht", true); }
    public static void torrentDht(boolean v) { p.edit().putBoolean("torrent_dht", v).apply(); }
    public static int torrentUploadKbps() { return p.getInt("torrent_up_kbps", 0); }
    public static void torrentUploadKbps(int v) { p.edit().putInt("torrent_up_kbps", v).apply(); }
    public static boolean torrentAck() { return p.getBoolean("torrent_ack", false); }
    public static void torrentAck(boolean v) { p.edit().putBoolean("torrent_ack", v).apply(); }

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

    /** "google", "custom" or "blank" */
    public static String homeMode() { return p.getString("home_mode", "google"); }
    public static void homeMode(String v) { p.edit().putString("home_mode", v).apply(); }
    public static String homeUrl() { return p.getString("home_url", ""); }
    public static void homeUrl(String v) { p.edit().putString("home_url", v).apply(); }
    public static boolean newTabHome() { return p.getBoolean("new_tab_home", true); }
    public static void newTabHome(boolean v) { p.edit().putBoolean("new_tab_home", v).apply(); }
    public static boolean startHome() { return p.getBoolean("start_home", false); }
    public static void startHome(boolean v) { p.edit().putBoolean("start_home", v).apply(); }

    /** Adds https:// when missing; null when the text is not a usable address. */
    public static String normalizeHome(String in) {
        if (in == null) return null;
        String u = in.trim();
        if (u.isEmpty() || u.contains(" ")) return null;
        String l = u.toLowerCase(java.util.Locale.US);
        if (!l.startsWith("http://") && !l.startsWith("https://")) u = "https://" + u;
        try {
            String h = new java.net.URI(u).getHost();
            if (h == null || h.isEmpty() || !(h.contains(".") || h.equals("localhost"))) return null;
        } catch (Exception e) {
            return null;
        }
        return u;
    }

    public static boolean rulesAuto() { return p.getBoolean("rules_auto", true); }
    public static void rulesAuto(boolean v) { p.edit().putBoolean("rules_auto", v).apply(); }
    /** epoch millis of the last successful list download, 0 = never */
    public static long rulesUpdated() { return p.getLong("rules_updated", 0); }
    public static void rulesUpdated(long v) { p.edit().putLong("rules_updated", v).apply(); }
    public static long rulesTried() { return p.getLong("rules_tried", 0); }
    public static void rulesTried(long v) { p.edit().putLong("rules_tried", v).apply(); }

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
