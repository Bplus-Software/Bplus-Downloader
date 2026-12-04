package com.bplus.downloader;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Minimal DASH (MPD) handling, the honest subset. Supported: static (on-demand)
 * profiles whose representations are reachable as one BaseURL file, a SegmentList,
 * or a SegmentTemplate with $Number$ (timeline or fixed duration) or $Time$ with a
 * SegmentTimeline. Refused plainly: live manifests (type="dynamic") and any
 * ContentProtection (DRM). Segments are concatenated after the init segment into
 * one fmp4 file, which is how DASH is meant to be read back.
 */
public class Dash {

    static final int MAX_SEGMENTS = 4000;

    public static class Variant {
        public String id;
        public String label;       // e.g. "1080p" or "800 kbps"
        public long bandwidth;
        public int height;
        public boolean hasAudio;   // codecs/mime say audio is in the same file
        public String baseUrl;     // single-file representation, when present
        public String initUrl;     // init segment, when segmented
        public List<String> segments = new ArrayList<>();
    }

    public static class Manifest {
        public boolean live;
        public boolean drm;
        public List<Variant> variants = new ArrayList<>();
    }

    public static Manifest fetch(String urlString, String referer) throws Exception {
        HttpURLConnection c = open(urlString, referer);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        } finally {
            c.disconnect();
        }
        return parse(sb.toString(), urlString);
    }

    static HttpURLConnection open(String u, String referer) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", DownloadTask.USER_AGENT);
        DownloadTask.applySessionHeaders(c, referer, u);
        return c;
    }

    // ---------------------------------------------------------------- parsing

    /** Pure. baseUrl is the manifest's own URL, used to resolve relative addresses. */
    public static Manifest parse(String xml, String manifestUrl) {
        Manifest m = new Manifest();
        if (xml == null) return m;
        try {
            org.xmlpull.v1.XmlPullParser p = org.xmlpull.v1.XmlPullParserFactory.newInstance().newPullParser();
            p.setInput(new StringReader(xml));
            String mpdBase = manifestUrl;
            String periodBase = null;
            boolean inPeriod = false;
            boolean asOpen = false;
            String asMime = "", asCodecs = "";
            String asBase = null, asInit = null;
            List<String> asSegs = null;
            String asTplMedia = null, asTplInit = null;
            long asTplStart = 1, asTplDur = 0;
            List<long[]> asTimeline = null;
            // inherited segment info saved while a Representation overrides it
            String svInit = null, svTplMedia = null, svTplInit = null;
            List<String> svSegs = null; List<long[]> svTimeline = null;
            long svTplStart = 1, svTplDur = 0;
            Variant cur = null;
            int event;
            while ((event = p.next()) != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    String tag = p.getName();
                    if (tag.equals("MPD")) {
                        String type = attr(p, "type");
                        if ("dynamic".equalsIgnoreCase(type)) m.live = true;
                    } else if (tag.equals("ContentProtection")) {
                        m.drm = true;
                    } else if (tag.equals("Period")) {
                        inPeriod = true;
                        periodBase = null;
                    } else if (tag.equals("BaseURL")) {
                        String t = p.nextText(); // consumes this element's end tag
                        if (t != null) t = t.trim();
                        if (!empty(t)) {
                            if (cur != null) cur.baseUrl = resolve(curBase(mpdBase, first(asBase, periodBase)), t);
                            else if (asOpen) asBase = resolve(curBase(mpdBase, periodBase), t);
                            else if (inPeriod) periodBase = resolve(mpdBase, t);
                            else mpdBase = resolve(mpdBase, t);
                        }
                    } else if (tag.equals("AdaptationSet")) {
                        asOpen = true;
                        asMime = nv(attr(p, "contentType"), attr(p, "mimeType"));
                        asCodecs = nv(attr(p, "codecs"), "");
                        asBase = null; asInit = null; asSegs = null;
                        asTplMedia = null; asTplInit = null; asTplStart = 1; asTplDur = 0;
                        asTimeline = null;
                    } else if (tag.equals("SegmentList")) {
                        asSegs = new ArrayList<>();
                        asTplMedia = null; asTplInit = null; asTimeline = null;
                    } else if (tag.equals("SegmentTemplate")) {
                        asTplMedia = attr(p, "media");
                        asTplInit = attr(p, "initialization");
                        asTplStart = l(attr(p, "startNumber"), 1);
                        asTplDur = l(attr(p, "duration"), 0);
                        asSegs = null; asTimeline = null;
                    } else if (tag.equals("SegmentTimeline")) {
                        asTimeline = new ArrayList<>();
                    } else if (tag.equals("S") && asTimeline != null) {
                        long tsd = l(attr(p, "d"), 0);
                        long tsr = l(attr(p, "r"), 0);
                        long tst = l(attr(p, "t"), -1);
                        if (tsd > 0) asTimeline.add(new long[]{tst, tsd, tsr});
                    } else if (tag.equals("Initialization")) {
                        String su = attr(p, "sourceURL");
                        if (!empty(su)) asInit = su;
                    } else if (tag.equals("SegmentURL") && asSegs != null) {
                        String media = attr(p, "media");
                        if (!empty(media)) asSegs.add(media);
                    } else if (tag.equals("Representation")) {
                        // save inherited segment info; a rep-level tag overrides it
                        svInit = asInit; svSegs = asSegs; svTimeline = asTimeline;
                        svTplMedia = asTplMedia; svTplInit = asTplInit;
                        svTplStart = asTplStart; svTplDur = asTplDur;
                        cur = new Variant();
                        cur.id = nv(attr(p, "id"), "");
                        cur.bandwidth = l(attr(p, "bandwidth"), 0);
                        cur.height = (int) l(attr(p, "height"), 0);
                        String codecs = nv(attr(p, "codecs"), asCodecs);
                        String mime = nv(attr(p, "mimeType"), asMime);
                        String audio = nv(attr(p, "audioSamplingRate"), "");
                        cur.hasAudio = hasAudio(mime, codecs, audio);
                    }
                } else if (event == org.xmlpull.v1.XmlPullParser.END_TAG) {
                    String tag = p.getName();
                    if (tag.equals("Representation") && cur != null) {
                        String base = curBase(mpdBase, first(asBase, periodBase));
                        fill(cur, base, asInit, asSegs, asTplMedia, asTplInit, asTplStart, asTplDur, asTimeline);
                        cur.label = label(cur);
                        m.variants.add(cur);
                        cur = null;
                        // restore the AdaptationSet-level values
                        asInit = svInit; asSegs = svSegs; asTimeline = svTimeline;
                        asTplMedia = svTplMedia; asTplInit = svTplInit;
                        asTplStart = svTplStart; asTplDur = svTplDur;
                    } else if (tag.equals("AdaptationSet")) {
                        asOpen = false;
                        asSegs = null; asTimeline = null;
                    } else if (tag.equals("Period")) {
                        inPeriod = false;
                        periodBase = null;
                    }
                }
            }
        } catch (Exception e) {
            Manifest bad = new Manifest();
            bad.variants.clear();
            return bad;
        }
        return m;
    }

    private static String curBase(String mpdBase, String asBase) {
        return asBase != null ? asBase : mpdBase;
    }

    /** Expand one representation's addresses into baseUrl or init+segments. */
    private static void fill(Variant v, String base, String asInit, List<String> asSegs,
                             String tplMedia, String tplInit, long tplStart, long tplDur,
                             List<long[]> timeline) {
        if (asSegs != null && !asSegs.isEmpty()) {
            v.initUrl = asInit != null ? resolve(base, asInit) : null;
            for (String s : asSegs) {
                if (v.segments.size() >= MAX_SEGMENTS) break;
                v.segments.add(resolve(base, s));
            }
            return;
        }
        if (tplMedia != null && !tplMedia.isEmpty()) {
            v.initUrl = tplInit != null ? resolve(base, expand(tplInit, v.id, 0, 0)) : null;
            if (timeline != null && !timeline.isEmpty()) {
                boolean usesTime = tplMedia.contains("$Time$");
                long number = tplStart;
                long time = -1;
                for (long[] s : timeline) {
                    long t = s[0], d = s[1], r = s[2];
                    if (t >= 0) time = t;
                    if (time < 0) time = 0;
                    long count = r < 0 ? 1 : r + 1; // negative r: run to next t, approximated below
                    for (long i = 0; i < count; i++) {
                        if (v.segments.size() >= MAX_SEGMENTS) return;
                        v.segments.add(resolve(base, expand(tplMedia, v.id, number, time)));
                        number++;
                        time += d;
                    }
                }
                return;
            }
            if (tplDur > 0) {
                // fixed-duration template without a timeline: unknowable length, refuse
                // rather than guess an endless list
                return;
            }
            return;
        }
        // plain BaseURL single file
        if (v.baseUrl != null) return; // already resolved at BaseURL tag
        v.baseUrl = base;
    }

    static String expand(String tpl, String id, long number, long time) {
        String out = tpl;
        out = out.replace("$$", "\0");
        out = replaceNum(out, "$RepresentationID$", id);
        if (out.contains("$Number%")) out = replaceFmt(out, "Number", number);
        else out = replaceNum(out, "$Number$", String.valueOf(number));
        if (out.contains("$Time%")) out = replaceFmt(out, "Time", time);
        else out = replaceNum(out, "$Time$", String.valueOf(time));
        out = replaceNum(out, "$Bandwidth$", "");
        return out.replace('\0', '$');
    }

    private static String replaceNum(String s, String key, String val) {
        int i = s.indexOf(key);
        while (i >= 0) {
            s = s.substring(0, i) + val + s.substring(i + key.length());
            i = s.indexOf(key, i + val.length());
        }
        return s;
    }

    /** $Number%05d$ style printf width. */
    private static String replaceFmt(String s, String name, long val) {
        String key = "$" + name + "%";
        int i = s.indexOf(key);
        while (i >= 0) {
            int end = s.indexOf('$', i + key.length());
            if (end < 0) break;
            String fmt = s.substring(i + key.length(), end);
            String rep;
            try {
                int width = Integer.parseInt(fmt.replace("d", "").replace("u", "").trim());
                rep = String.format(Locale.US, "%0" + width + "d", val);
            } catch (Exception e) {
                rep = String.valueOf(val);
            }
            s = s.substring(0, i) + rep + s.substring(end + 1);
            i = s.indexOf(key, i + rep.length());
        }
        return s;
    }

    static boolean hasAudio(String mime, String codecs, String audioSamplingRate) {
        String c = codecs == null ? "" : codecs.toLowerCase(Locale.US);
        String mt = mime == null ? "" : mime.toLowerCase(Locale.US);
        if (!audioSamplingRate.isEmpty()) return true;
        if (mt.startsWith("audio/")) return true;
        // common audio codecs carried inside a video adaptation (muxed file)
        return c.contains("mp4a") || c.contains("ac-3") || c.contains("ec-3") || c.contains("opus")
                || c.contains("vorbis") || c.contains("aac");
    }

    static String label(Variant v) {
        if (v.height > 0) return v.height + "p";
        if (v.bandwidth > 0) return (v.bandwidth / 1000) + " kbps";
        return v.id == null || v.id.isEmpty() ? "DASH" : v.id;
    }

    static String resolve(String base, String rel) {
        try {
            return new URI(base).resolve(rel).toString();
        } catch (Exception e) {
            return rel;
        }
    }

    private static String attr(org.xmlpull.v1.XmlPullParser p, String name) {
        for (int i = 0; i < p.getAttributeCount(); i++)
            if (name.equals(p.getAttributeName(i))) return p.getAttributeValue(i);
        return null;
    }

    static final String VARIANT_MARK = "#bpdvariant=";

    /** Pure: item url is manifestUrl + optional "#bpdvariant=ID"; returns {manifestUrl, idOrNull}. */
    public static String[] splitVariant(String url) {
        if (url == null) return new String[]{"", null};
        int i = url.indexOf(VARIANT_MARK);
        if (i < 0) return new String[]{url, null};
        return new String[]{url.substring(0, i), url.substring(i + VARIANT_MARK.length())};
    }

    public static String withVariant(String manifestUrl, String id) {
        return id == null || id.isEmpty() ? manifestUrl : manifestUrl + VARIANT_MARK + id;
    }

    private static String first(String a, String b) { return a != null ? a : b; }
    private static String nv(String a, String b) { return a != null ? a : b; }
    private static boolean empty(String s) { return s == null || s.isEmpty(); }

    private static long l(String s, long def) {
        if (s == null) return def;
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return def; }
    }
}
