package com.bplus.downloader;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Filter lists and our small YouTube rules file. Lists (EasyList, EasyPrivacy by
 * "The EasyList authors", https://easylist.to/, GPLv3 / CC BY-SA 3.0) are downloaded
 * on the device from their official addresses and are NOT bundled. Downloaded
 * files are data only; they are validated and the last good copy is kept.
 */
public class RulesStore {

    static final String EASYLIST = "https://easylist.to/easylist/easylist.txt";
    static final String EASYPRIVACY = "https://easylist.to/easylist/easyprivacy.txt";
    static final String COOKIES = "https://secure.fanboy.co.nz/fanboy-cookiemonster.txt";
    static final String ANNOY = "https://secure.fanboy.co.nz/fanboy-annoyance.txt";
    static final String ARABIC = "https://raw.githubusercontent.com/easylist/listear/master/Liste_AR.txt";
    static final String UBO_FILTERS = "https://ublockorigin.github.io/uAssets/filters/filters.min.txt";
    static final String UBO_UNBREAK = "https://ublockorigin.github.io/uAssets/filters/unbreak.min.txt";
    static final String UBO_PRIVACY = "https://ublockorigin.github.io/uAssets/filters/privacy.min.txt";
    static final String HOSTS = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts";
    static final String MALWARE_HOSTS = "https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-hosts.txt";
    /** Set once the first load of the filter lists and the hosts lists has finished. */
    static volatile boolean rulesReady, hostsReady;

    public static boolean isReady() { return rulesReady && hostsReady; }

    /** Waits (on a network thread) until the first load is done, so the first page is filtered too. */
    public static void awaitReady(long maxMs) {
        long end = System.currentTimeMillis() + maxMs;
        while (!isReady() && System.currentTimeMillis() < end) {
            try { Thread.sleep(25); } catch (InterruptedException e) { return; }
        }
    }

    static final String BPLUS_RULES =
            "https://raw.githubusercontent.com/Bplus-Software/Bplus-Downloader/main/rules/bplus-rules.json";
    static final long DAY = 24L * 60 * 60 * 1000;

    /** Our own rules (YouTube ad fields and selectors). Validated; defaults are in the asset. */
    public static class Yt {
        public int version;
        public List<String> fields = new ArrayList<>();
        public List<String> selectors = new ArrayList<>();
        public List<String> filters = new ArrayList<>();
    }

    private static volatile Yt yt;
    private static volatile boolean updating;
    private static volatile String lastError = "";

    public static Yt yt() { return yt; }
    public static String lastError() { return lastError; }
    public static boolean isUpdating() { return updating; }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "rules");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    // ---------------------------------------------------------------- pure validation

    private static final Pattern FIELD = Pattern.compile("[A-Za-z0-9_]{1,40}");

    /** Pure: returns null when the JSON is not an acceptable rules file. */
    static Yt parseRules(String json) {
        try {
            JSONObject o = new JSONObject(json);
            Yt y = new Yt();
            y.version = o.getInt("version");
            JSONArray f = o.getJSONArray("ytAdFields");
            if (f.length() == 0 || f.length() > 30) return null;
            for (int i = 0; i < f.length(); i++) {
                String s = f.getString(i);
                if (!FIELD.matcher(s).matches()) return null;
                y.fields.add(s);
            }
            JSONArray sel = o.getJSONArray("ytSelectors");
            if (sel.length() > 300) return null;
            for (int i = 0; i < sel.length(); i++) {
                String s = sel.getString(i);
                if (s.length() > 200 || s.contains("{") || s.contains("}") || s.contains(";")) return null;
                y.selectors.add(s);
            }
            JSONArray fl = o.optJSONArray("filters");
            if (fl != null) {
                if (fl.length() > 1000) return null;
                for (int i = 0; i < fl.length(); i++) {
                    String s = fl.getString(i);
                    if (s.length() > 300) return null;
                    y.filters.add(s);
                }
            }
            return y;
        } catch (Exception e) {
            return null;
        }
    }

    /** Pure: a downloaded list must look like a filter list of sensible size. */
    static boolean looksLikeList(byte[] data) { return looksLikeList(data, 100_000); }

    /** Same check with a smaller floor for short lists (Liste AR, uBlock unbreak). */
    static boolean looksLikeList(byte[] data, int minBytes) {
        if (data == null || data.length < minBytes || data.length > 20_000_000) return false;
        String head = new String(data, 0, Math.min(200, data.length), StandardCharsets.UTF_8);
        return head.startsWith("[Adblock") || head.contains("! Title:");
    }

    // ---------------------------------------------------------------- loading

    /** Pure: a downloaded hosts file must look like one (0.0.0.0 / 127.0.0.1 lines) and have sensible size. */
    static boolean looksLikeHosts(byte[] data, int minBytes) {
        if (data == null || data.length < minBytes || data.length > 20_000_000) return false;
        String text = new String(data, 0, Math.min(4000, data.length), StandardCharsets.UTF_8);
        return text.contains("\n0.0.0.0 ") || text.contains("\n127.0.0.1 ");
    }

    /** Builds the engine from the stored lists and our rules. Safe to call from a background thread. */
    public static void load(Context ctx) {
        try {
            Yt y = null;
            File mine = new File(dir(ctx), "bplus-rules.json");
            if (mine.exists()) y = parseRules(readFile(mine));
            if (y == null) y = parseRules(readAsset(ctx, "rules_builtin.json"));
            if (y == null) {
                y = new Yt();
                y.fields.add("adPlacements");
            }
            yt = y;
            FilterEngine ads = engineFrom(ctx, "easylist.txt", "ubo-filters.txt", "ubo-unbreak.txt");
            for (String l : y.filters) ads.addLine(l);
            FilterEngine privacy = engineFrom(ctx, "easyprivacy.txt", "ubo-privacy.txt");
            FilterEngine.setArabic(Prefs.listAr() ? engineFrom(ctx, "liste_ar.txt") : new FilterEngine());
            FilterEngine cookies = Prefs.shieldCookies() ? engineFrom(ctx, "cookies.txt") : new FilterEngine();
            FilterEngine annoy = Prefs.shieldAnnoy() ? engineFrom(ctx, "annoyances.txt") : new FilterEngine();
            FilterEngine.setLists(ads, privacy, cookies, annoy);
        } catch (Throwable t) {
            lastError = String.valueOf(t.getMessage());
        } finally {
            rulesReady = true;
        }
    }

    private static FilterEngine engineFrom(Context ctx, String... names) {
        FilterEngine e = new FilterEngine();
        for (String name : names) {
            File f = new File(dir(ctx), name);
            if (!f.exists()) continue;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8))) {
                e.addLines(r);
            } catch (Exception ignored) {
                // a bad file leaves this list empty; the others still work
            }
        }
        return e;
    }

    /** After a switch changes: fetch a list that is on but missing, then rebuild. */
    public static void refreshForPrefs(Context ctx) {
        boolean missing = (Prefs.shieldCookies() && !new File(dir(ctx), "cookies.txt").exists())
                || (Prefs.shieldAnnoy() && !new File(dir(ctx), "annoyances.txt").exists())
                || (Prefs.listAr() && !new File(dir(ctx), "liste_ar.txt").exists())
                || (Prefs.shieldMalware() && !new File(dir(ctx), "malware-hosts.txt").exists());
        if (missing && !updating) updateAsync(ctx, null);
        else { loadAsync(ctx); AdBlocker.reload(ctx); }
    }

    public static void loadAsync(Context ctx) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> load(app), "rules-load").start();
    }

    // ---------------------------------------------------------------- updating

    /** Daily check; does nothing when disabled or tried within the last day. */
    public static void maybeUpdate(Context ctx) {
        if (!Prefs.rulesAuto()) return;
        if (System.currentTimeMillis() - Prefs.rulesTried() < DAY) return;
        updateAsync(ctx, null);
    }

    private static volatile int lastFailed = 0;
    public interface Done { void done(boolean ok); }

    public static synchronized void updateAsync(Context ctx, Done cb) {
        if (updating) return;
        updating = true;
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            boolean ok = false;
            boolean any = false;
            try {
                Prefs.rulesTried(System.currentTimeMillis());
                lastFailed = 0;
                any = updateNow(app);
                ok = any && lastFailed == 0;
                // a partly failed update is retried in about 3 hours, not tomorrow
                if (!ok) Prefs.rulesTried(System.currentTimeMillis() - DAY + 3L * 3600_000L);
            } catch (Throwable t) {
                lastError = String.valueOf(t.getMessage());
            } finally {
                updating = false;
            }
            if (any) {
                if (ok) Prefs.rulesUpdated(System.currentTimeMillis());
                load(app);
                AdBlocker.reload(app);
            }
            if (cb != null) cb.done(ok);
        }, "rules-update").start();
    }

    private static boolean updateNow(Context ctx) throws Exception {
        boolean any = false;
        int failed = 0;
        lastError = "";
        byte[] el = fetch(EASYLIST);
        if (looksLikeList(el)) { replace(ctx, "easylist.txt", el); any = true; }
        else { lastError = "easylist rejected"; failed++; }
        byte[] ep = fetch(EASYPRIVACY);
        if (looksLikeList(ep)) { replace(ctx, "easyprivacy.txt", ep); any = true; } else failed++;
        if (Prefs.shieldCookies()) {
            byte[] ck = fetch(COOKIES);
            if (looksLikeList(ck)) { replace(ctx, "cookies.txt", ck); any = true; } else failed++;
        }
        if (Prefs.shieldAnnoy()) {
            byte[] an = fetch(ANNOY);
            if (looksLikeList(an)) { replace(ctx, "annoyances.txt", an); any = true; } else failed++;
        }
        byte[] uf = fetch(UBO_FILTERS);
        if (looksLikeList(uf, 100_000)) { replace(ctx, "ubo-filters.txt", uf); any = true; } else failed++;
        byte[] ub = fetch(UBO_UNBREAK);
        if (looksLikeList(ub, 20_000)) { replace(ctx, "ubo-unbreak.txt", ub); any = true; } else failed++;
        byte[] up = fetch(UBO_PRIVACY);
        if (looksLikeList(up, 20_000)) { replace(ctx, "ubo-privacy.txt", up); any = true; } else failed++;
        if (Prefs.listAr()) {
            byte[] ar = fetch(ARABIC);
            if (looksLikeList(ar, 20_000)) { replace(ctx, "liste_ar.txt", ar); any = true; } else failed++;
        }
        byte[] hs = fetch(HOSTS);
        if (looksLikeHosts(hs, 500_000)) { replace(ctx, "hosts.txt", hs); any = true; } else failed++;
        if (Prefs.shieldMalware()) {
            byte[] mh = fetch(MALWARE_HOSTS);
            if (looksLikeHosts(mh, 5_000)) { replace(ctx, "malware-hosts.txt", mh); any = true; } else failed++;
        }
        try {
            byte[] mine = fetch(BPLUS_RULES);
            if (mine != null) {
                Yt y = parseRules(new String(mine, StandardCharsets.UTF_8));
                Yt cur = yt;
                if (y != null && (cur == null || y.version >= cur.version)) {
                    replace(ctx, "bplus-rules.json", mine);
                    any = true;
                }
            }
        } catch (Exception ignored) {
            // our rules file is optional
        }
        lastFailed = failed;
        return any;
    }

    private static void replace(Context ctx, String name, byte[] data) throws Exception {
        File tmp = new File(dir(ctx), name + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(data); }
        File dst = new File(dir(ctx), name);
        if (!tmp.renameTo(dst)) {
            dst.delete();
            if (!tmp.renameTo(dst)) throw new Exception("rename failed");
        }
    }

    private static byte[] fetch(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "bplus-downloader");
        try {
            if (c.getResponseCode() != 200) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 20_000_000) return null;
                }
            }
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private static String readFile(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) { return readAll(in); }
    }

    private static String readAsset(Context ctx, String name) {
        try (InputStream in = ctx.getAssets().open(name)) { return readAll(in); }
        catch (Exception e) { return ""; }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }
}
