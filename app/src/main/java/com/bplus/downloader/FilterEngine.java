package com.bplus.downloader;

import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Small filter-list engine for a useful subset of the EasyList / uBlock syntax.
 * Network rules: ||host^, ||host/path, plain substrings, | anchors, * and ^,
 * $third-party / $~third-party / $domain=, and @@ exceptions.
 * Cosmetic rules: ##selector (generic and per-domain).
 * Anything it cannot honour exactly (resource-type options, regex rules,
 * redirects, procedural selectors, scriptlets) is skipped, never guessed.
 * Content blocking only.
 */
public class FilterEngine {

    private static volatile FilterEngine current = new FilterEngine();

    public static FilterEngine get() { return current; }
    public static void set(FilterEngine e) { current = e; }

    static final int MAX_GENERIC = 12000;
    static final int MAX_OTHER = 6000;

    private static class Rule {
        String pattern;
        boolean hostAnchor, startAnchor, endAnchor;
        int party;            // 0 any, 1 third-party only, 2 first-party only
        String[] domInc, domExc;
        int types, notTypes; // request-type masks (0 = any)
        boolean popup;       // $popup: applies to navigations that open a new page
    }

    private static class Index {
        final Map<String, List<Rule>> byHost = new HashMap<>();
        final Map<String, List<Rule>> byToken = new HashMap<>();
        final List<Rule> other = new ArrayList<>();
        int count;

        void add(Rule r) {
            count++;
            if (r.hostAnchor) {
                int end = r.pattern.length();
                for (int i = 0; i < r.pattern.length(); i++) {
                    char c = r.pattern.charAt(i);
                    if (c == '^' || c == '/' || c == '*' || c == '?' || c == ':') { end = i; break; }
                }
                String h = r.pattern.substring(0, end);
                if (h.indexOf('.') > 0 && !h.endsWith(".")) {
                    byHost.computeIfAbsent(h, k -> new ArrayList<>()).add(r);
                    return;
                }
            }
            String tok = bestToken(r);
            if (tok != null) {
                byToken.computeIfAbsent(tok, k -> new ArrayList<>()).add(r);
            } else if (other.size() < MAX_OTHER) {
                other.add(r);
            } else {
                count--;
            }
        }

        boolean matches(String url, String urlHost, boolean thirdParty, String pageHost, int type) {
            // host-anchored rules: the host and each parent domain
            String h = urlHost;
            while (h != null && !h.isEmpty()) {
                List<Rule> l = byHost.get(h);
                if (l != null) for (Rule r : l) if (ruleMatches(r, url, urlHost, thirdParty, pageHost, type)) return true;
                int dot = h.indexOf('.');
                if (dot < 0) break;
                h = h.substring(dot + 1);
            }
            // token rules
            int n = url.length(), i = 0;
            while (i < n) {
                while (i < n && !isTok(url.charAt(i))) i++;
                int s = i;
                while (i < n && isTok(url.charAt(i))) i++;
                if (i - s >= 3) {
                    List<Rule> l = byToken.get(url.substring(s, i));
                    if (l != null) for (Rule r : l) if (ruleMatches(r, url, urlHost, thirdParty, pageHost, type)) return true;
                }
            }
            for (Rule r : other) if (ruleMatches(r, url, urlHost, thirdParty, pageHost, type)) return true;
            return false;
        }
    }

    private final Index block = new Index();
    private final Index allow = new Index();
    private final Index popupBlock = new Index();
    private final Index popupAllow = new Index();
    private final List<String> generic = new ArrayList<>();
    private final Map<String, List<String>> perDomain = new HashMap<>();
    private int cosmeticCount;

    public int networkRuleCount() { return block.count + allow.count + popupBlock.count + popupAllow.count; }
    public int cosmeticRuleCount() { return cosmeticCount; }

    // ---------------------------------------------------------------- parsing

    public void addLines(BufferedReader r) throws java.io.IOException {
        String line;
        while ((line = r.readLine()) != null) addLine(line);
    }

    public void addLine(String raw) {
        if (raw == null) return;
        String line = raw.trim();
        if (line.isEmpty() || line.charAt(0) == '!' || line.charAt(0) == '[') return;
        int exc = line.indexOf("#@#");
        if (exc > 0) { addCosmeticException(line.substring(0, exc), line.substring(exc + 3)); return; }
        if (line.contains("#@#") || line.contains("#?#") || line.contains("#$#")
                || line.contains("#%#") || line.contains("##+js")) return;
        int cos = line.indexOf("##");
        if (cos >= 0) { addCosmetic(line.substring(0, cos), line.substring(cos + 2)); return; }
        if (line.contains("#")  && line.matches(".*#[@?$%]?#.*")) return;
        addNetwork(line);
    }

    private final Map<String, Set<String>> cosmeticExc = new HashMap<>();

    /** domain#@#selector: the selector is not hidden on that domain (and its subdomains). */
    private void addCosmeticException(String domains, String sel) {
        sel = sel.trim();
        if (sel.isEmpty() || sel.length() > 300) return;
        for (String d : domains.split(",")) {
            d = d.trim().toLowerCase(Locale.US);
            if (d.isEmpty() || d.startsWith("~") || d.contains("*") || d.indexOf('.') < 0) continue;
            cosmeticExc.computeIfAbsent(d, k -> new HashSet<>()).add(sel);
        }
    }

    private static final String[] BAD_SEL = {":has-text", ":-abp", ":xpath", ":contains", ":matches-css",
            ":matches-path", ":upward", ":remove", ":style", ":min-text", ":watch-attr", ":others", ":nth-ancestor"};

    private void addCosmetic(String domains, String sel) {
        sel = sel.trim();
        if (sel.isEmpty() || sel.length() > 300) return;
        for (String b : BAD_SEL) if (sel.contains(b)) return;
        if (!sel.matches("[A-Za-z0-9_\\-#.\\[\\]=\"'*~^$|>+ ,:()%@/\\\\]+")) return;
        if (sel.contains("{") || sel.contains("}")) return;
        if (domains.isEmpty()) {
            if (generic.size() < MAX_GENERIC) { generic.add(sel); cosmeticCount++; }
            return;
        }
        boolean any = false;
        for (String d : domains.split(",")) {
            d = d.trim().toLowerCase(Locale.US);
            if (d.isEmpty() || d.startsWith("~") || d.contains("*") || d.indexOf('.') < 0) continue;
            perDomain.computeIfAbsent(d, k -> new ArrayList<>()).add(sel);
            any = true;
        }
        if (any) cosmeticCount++;
    }

    private static final Set<String> TYPE_OPTS = new HashSet<>(java.util.Arrays.asList(
            "script", "image", "stylesheet", "xmlhttprequest", "xhr", "subdocument", "frame", "media",
            "font", "ping", "object", "other", "websocket", "popup", "document", "doc", "css",
            "object-subrequest", "webrtc", "inline-script", "inline-font", "elemhide", "generichide",
            "genericblock", "ghide", "ehide"));

    public static final int T_SCRIPT = 1, T_IMAGE = 2, T_STYLE = 4, T_XHR = 8, T_SUBDOC = 16,
            T_MEDIA = 32, T_FONT = 64, T_PING = 128, T_OBJECT = 256, T_WS = 512, T_OTHER = 1024;

    /** Request types we can tell apart; the rest of TYPE_OPTS (popup, document ...) stay unsupported. */
    static int typeBit(String o) {
        switch (o) {
            case "script": return T_SCRIPT;
            case "image": return T_IMAGE;
            case "stylesheet": case "css": return T_STYLE;
            case "xmlhttprequest": case "xhr": return T_XHR;
            case "subdocument": case "frame": return T_SUBDOC;
            case "media": return T_MEDIA;
            case "font": return T_FONT;
            case "ping": return T_PING;
            case "object": return T_OBJECT;
            case "websocket": return T_WS;
            case "other": return T_OTHER;
            default: return 0;
        }
    }

    /**
     * Best guess of a sub-request's type from its URL and request headers.
     * 0 means unknown: rules that name types then do not apply (fail safe).
     */
    public static int typeOf(String url, String accept, String requestedWith, boolean mainFrame) {
        if (mainFrame || url == null) return 0;
        String u = url.toLowerCase(Locale.US);
        int q = u.indexOf('?'); if (q >= 0) u = u.substring(0, q);
        int h = u.indexOf('#'); if (h >= 0) u = u.substring(0, h);
        int dot = u.lastIndexOf('.'), slash = u.lastIndexOf('/');
        String ext = dot > slash ? u.substring(dot + 1) : "";
        switch (ext) {
            case "js": case "mjs": return T_SCRIPT;
            case "css": return T_STYLE;
            case "png": case "jpg": case "jpeg": case "gif": case "webp": case "svg": case "ico":
            case "avif": case "bmp": return T_IMAGE;
            case "woff": case "woff2": case "ttf": case "otf": case "eot": return T_FONT;
            case "mp4": case "webm": case "mp3": case "ogg": case "m4a": case "m3u8": case "mpd": return T_MEDIA;
            default: break;
        }
        String a = accept == null ? "" : accept.toLowerCase(Locale.US);
        if (a.startsWith("text/css")) return T_STYLE;
        if (a.startsWith("image/")) return T_IMAGE;
        if (requestedWith != null && requestedWith.equalsIgnoreCase("XMLHttpRequest")) return T_XHR;
        if (a.startsWith("application/json")) return T_XHR;
        if (a.startsWith("text/html")) return T_SUBDOC;
        return 0;
    }

    /**
     * Request type from the Sec-Fetch-Dest header Chromium sends, which is exact; falls back
     * to the URL/Accept guess when the header is absent or says nothing useful.
     */
    public static int typeOf(String url, String accept, String requestedWith, String secFetchDest, boolean mainFrame) {
        if (mainFrame || url == null) return 0;
        if (secFetchDest != null) {
            switch (secFetchDest.trim().toLowerCase(Locale.US)) {
                case "script": case "worker": case "sharedworker": case "serviceworker": return T_SCRIPT;
                case "style": return T_STYLE;
                case "image": return T_IMAGE;
                case "font": return T_FONT;
                case "video": case "audio": case "track": return T_MEDIA;
                case "iframe": case "frame": return T_SUBDOC;
                case "object": case "embed": return T_OBJECT;
                case "empty":
                    if (requestedWith != null && requestedWith.equalsIgnoreCase("XMLHttpRequest")) return T_XHR;
                    break; // fetch(), beacons and pings all say "empty": not told apart
                default: break;
            }
        }
        return typeOf(url, accept, requestedWith, mainFrame);
    }

    private void addNetwork(String line) {
        boolean exception = false;
        if (line.startsWith("@@")) { exception = true; line = line.substring(2); }
        Rule r = new Rule();
        int d = line.lastIndexOf('$');
        if (d >= 0 && line.substring(d + 1).matches("[A-Za-z0-9_~,=|.\\-*]+")) {
            String opts = line.substring(d + 1);
            line = line.substring(0, d);
            for (String o : opts.split(",")) {
                String ol = o.toLowerCase(Locale.US);
                if (ol.equals("third-party") || ol.equals("3p")) r.party = 1;
                else if (ol.equals("~third-party") || ol.equals("1p") || ol.equals("first-party")) r.party = 2;
                else if (ol.equals("important") || ol.equals("match-case")) { /* ignored */ }
                else if (ol.equals("popup")) r.popup = true;
                else if (typeBit(ol.startsWith("~") ? ol.substring(1) : ol) != 0) {
                    int b = typeBit(ol.startsWith("~") ? ol.substring(1) : ol);
                    if (ol.startsWith("~")) r.notTypes |= b; else r.types |= b;
                }
                else if (ol.startsWith("domain=")) {
                    List<String> inc = new ArrayList<>(), exc = new ArrayList<>();
                    for (String x : ol.substring(7).split("\\|")) {
                        if (x.startsWith("~")) exc.add(x.substring(1)); else if (!x.isEmpty()) inc.add(x);
                    }
                    r.domInc = inc.isEmpty() ? null : inc.toArray(new String[0]);
                    r.domExc = exc.isEmpty() ? null : exc.toArray(new String[0]);
                } else {
                    return; // type options, redirects, csp, removeparam ...: cannot honour exactly
                }
            }
        }
        if (line.length() >= 2 && line.startsWith("/") && line.endsWith("/")) return; // regex rule
        line = line.toLowerCase(Locale.US);
        if (line.startsWith("||")) { r.hostAnchor = true; line = line.substring(2); }
        else if (line.startsWith("|")) { r.startAnchor = true; line = line.substring(1); }
        if (line.endsWith("|")) { r.endAnchor = true; line = line.substring(0, line.length() - 1); }
        if (line.length() < 3 || line.replace("*", "").replace("^", "").length() < 3) return;
        if (line.indexOf(' ') >= 0) return;
        r.pattern = line;
        if (r.popup) {
            // a popup rule that also names other request types is not honoured exactly: skip it
            if (r.types != 0 || r.notTypes != 0) return;
            (exception ? popupAllow : popupBlock).add(r);
            return;
        }
        (exception ? allow : block).add(r);
    }

    private static boolean isTok(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '%';
    }

    private static String bestToken(Rule r) {
        String p = r.pattern;
        String best = null;
        int i = 0, n = p.length();
        while (i < n) {
            while (i < n && !isTok(p.charAt(i))) i++;
            int s = i;
            while (i < n && isTok(p.charAt(i))) i++;
            if (i - s < 3) continue;
            boolean okBefore = s == 0 ? (r.startAnchor || r.hostAnchor) : p.charAt(s - 1) != '*';
            boolean okAfter = i < n && p.charAt(i) != '*';
            if (okBefore && okAfter && (best == null || i - s > best.length())) best = p.substring(s, i);
        }
        return best;
    }

    // --------------------------------------------------------------- matching

    private static boolean ruleMatches(Rule r, String url, String urlHost, boolean third, String pageHost, int type) {
        if (r.types != 0 || r.notTypes != 0) {
            // a rule that names request types only applies when we know the type
            if (type == 0) return false;
            if (r.types != 0 && (r.types & type) == 0) return false;
            if ((r.notTypes & type) != 0) return false;
        }
        if (r.party == 1 && !third) return false;
        if (r.party == 2 && third) return false;
        if (r.domInc != null || r.domExc != null) {
            if (pageHost == null || pageHost.isEmpty()) return false;
            if (r.domExc != null) for (String x : r.domExc) if (hostIn(pageHost, x)) return false;
            if (r.domInc != null) {
                boolean ok = false;
                for (String x : r.domInc) if (hostIn(pageHost, x)) { ok = true; break; }
                if (!ok) return false;
            }
        }
        int schemeEnd = url.indexOf("://");
        int hostStart = schemeEnd < 0 ? 0 : schemeEnd + 3;
        if (r.hostAnchor) {
            int hostEnd = hostStart;
            while (hostEnd < url.length() && "/?#:".indexOf(url.charAt(hostEnd)) < 0) hostEnd++;
            int pos = hostStart;
            while (pos < hostEnd) {
                if (globAt(url, pos, r)) return true;
                int dot = url.indexOf('.', pos);
                if (dot < 0 || dot >= hostEnd) break;
                pos = dot + 1;
            }
            return false;
        }
        if (r.startAnchor) return globAt(url, 0, r);
        for (int pos = 0; pos <= url.length(); pos++) if (globAt(url, pos, r)) return true;
        return false;
    }

    static boolean hostIn(String host, String dom) {
        return host.equals(dom) || host.endsWith("." + dom);
    }

    private static boolean isSep(char c) {
        return !((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '%');
    }

    private static boolean globAt(String u, int ui, Rule r) {
        String p = r.pattern;
        int pi = 0, starP = -1, starU = -1;
        int un = u.length(), pn = p.length();
        while (true) {
            if (pi == pn) {
                if (!r.endAnchor || ui == un) return true;
                if (starP < 0) return false;
                pi = starP + 1; ui = ++starU;
                continue;
            }
            char pc = p.charAt(pi);
            if (pc == '*') { starP = pi; starU = ui; pi++; continue; }
            if (pc == '^') {
                if (ui == un) { pi++; continue; } // ^ also matches the end of the URL
                if (isSep(u.charAt(ui))) { pi++; ui++; continue; }
            } else if (ui < un && u.charAt(ui) == pc) { pi++; ui++; continue; }
            if (starP < 0 || starU >= un) return false;
            pi = starP + 1; ui = ++starU;
        }
    }

    /** True when the request should be blocked. Never blocks main-frame loads (caller's job). */
    public boolean shouldBlock(String url, String pageHost) { return shouldBlock(url, pageHost, 0); }

    public boolean shouldBlock(String url, String pageHost, int type) {
        if (url == null || block.count == 0) return false;
        try {
            String lower = url.toLowerCase(Locale.US);
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
            String host = hostOf(lower);
            if (host.isEmpty()) return false;
            // video bytes can't be told apart from an ad by URL: never touch them
            if (host.endsWith("googlevideo.com") && lower.contains("/videoplayback")) return false;
            boolean third = isThirdParty(host, pageHost);
            if (allow.count > 0 && allow.matches(lower, host, third, pageHost, type)) return false;
            return block.matches(lower, host, third, pageHost, type);
        } catch (Exception e) {
            return false;
        }
    }

    /** True when navigating to url (opened from pageHost) matches a $popup block rule and no $popup exception. */
    public boolean popupBlocked(String url, String pageHost) {
        if (url == null || popupBlock.count == 0) return false;
        try {
            String lower = url.toLowerCase(Locale.US);
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
            String host = hostOf(lower);
            if (host.isEmpty()) return false;
            boolean third = isThirdParty(host, pageHost);
            if (popupAllow.count > 0 && popupAllow.matches(lower, host, third, pageHost, 0)) return false;
            return popupBlock.matches(lower, host, third, pageHost, 0);
        } catch (Exception e) {
            return false;
        }
    }

    static String hostOf(String lowerUrl) {
        int s = lowerUrl.indexOf("://");
        s = s < 0 ? 0 : s + 3;
        int e = s;
        while (e < lowerUrl.length() && "/?#:".indexOf(lowerUrl.charAt(e)) < 0) e++;
        String h = lowerUrl.substring(s, e);
        int at = h.lastIndexOf('@');
        return at >= 0 ? h.substring(at + 1) : h;
    }

    private static final Set<String> SLD = new HashSet<>(java.util.Arrays.asList(
            "co", "com", "org", "net", "gov", "edu", "ac"));

    static String baseDomain(String host) {
        String[] p = host.split("\\.");
        if (p.length <= 2) return host;
        int keep = (p[p.length - 1].length() == 2 && SLD.contains(p[p.length - 2])) ? 3 : 2;
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, p.length - keep); i < p.length; i++) {
            if (sb.length() > 0) sb.append('.');
            sb.append(p[i]);
        }
        return sb.toString();
    }

    static boolean isThirdParty(String host, String pageHost) {
        if (pageHost == null || pageHost.isEmpty()) return false;
        return !baseDomain(host).equals(baseDomain(pageHost.toLowerCase(Locale.US)));
    }

    /** Selectors to hide on this host: generic ones plus the ones for the host and its parents. */
    public List<String> selectorsFor(String host) {
        List<String> out = new ArrayList<>(generic);
        if (host != null) {
            String h = host.toLowerCase(Locale.US);
            while (!h.isEmpty()) {
                List<String> l = perDomain.get(h);
                if (l != null) out.addAll(l);
                int dot = h.indexOf('.');
                if (dot < 0) break;
                h = h.substring(dot + 1);
            }
            if (!cosmeticExc.isEmpty()) {
                h = host.toLowerCase(Locale.US);
                while (!h.isEmpty()) {
                    Set<String> x = cosmeticExc.get(h);
                    if (x != null) out.removeAll(x);
                    int dot = h.indexOf('.');
                    if (dot < 0) break;
                    h = h.substring(dot + 1);
                }
            }
        }
        return out;
    }

    // ------------------------------------------------- several lists, one switch each

    private static volatile FilterEngine privacyE = new FilterEngine();
    private static volatile FilterEngine cookiesE = new FilterEngine();
    private static volatile FilterEngine annoyE = new FilterEngine();

    private static volatile FilterEngine arabicE = new FilterEngine();

    public static void setArabic(FilterEngine e) { arabicE = e; }

    /** Liste AR (Arabic sites), when its switch is on. */
    public static boolean blockedByArabic(String url, String pageHost, int type) {
        return arabicE.shouldBlock(url, pageHost, type);
    }

    public static List<String> selectorsArabic(String host) { return arabicE.selectorsFor(host); }

    /** $popup rules from the ads lists (and Liste AR when on). */
    public static boolean popupBlockedBy(String url, String pageHost, boolean arabic) {
        return current.popupBlocked(url, pageHost) || (arabic && arabicE.popupBlocked(url, pageHost));
    }

    public static void setLists(FilterEngine ads, FilterEngine privacy, FilterEngine cookies, FilterEngine annoy) {
        current = ads; privacyE = privacy; cookiesE = cookies; annoyE = annoy;
    }

    /** Blocked by any list whose switch is on (ads list = EasyList and our rules). */
    public static boolean blockedBy(String url, String pageHost, int type,
                                    boolean ads, boolean trackers, boolean cookies, boolean annoy) {
        return (ads && current.shouldBlock(url, pageHost, type))
                || (trackers && privacyE.shouldBlock(url, pageHost, type))
                || (cookies && cookiesE.shouldBlock(url, pageHost, type))
                || (annoy && annoyE.shouldBlock(url, pageHost, type));
    }

    public static List<String> selectorsFrom(String host, boolean ads, boolean trackers, boolean cookies, boolean annoy) {
        List<String> out = new ArrayList<>();
        if (ads) out.addAll(current.selectorsFor(host));
        if (trackers) out.addAll(privacyE.selectorsFor(host));
        if (cookies) out.addAll(cookiesE.selectorsFor(host));
        if (annoy) out.addAll(annoyE.selectorsFor(host));
        return out;
    }

    public static int totalRules() {
        FilterEngine[] all = {current, privacyE, cookiesE, annoyE, arabicE};
        int n = 0;
        for (FilterEngine e : all) n += e.networkRuleCount() + e.cosmeticRuleCount();
        return n;
    }
}
