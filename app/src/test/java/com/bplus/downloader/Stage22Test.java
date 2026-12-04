package com.bplus.downloader;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class Stage22Test {

    // ---------------------------------------------------------------- DASH

    private static final String BASE = "https://cdn.example.com/v/manifest.mpd";

    private static final String TIMELINE_MPD =
            "<?xml version=\"1.0\"?><MPD type=\"static\"><Period>"
            + "<AdaptationSet mimeType=\"video/mp4\" codecs=\"avc1.64001f\">"
            + "<SegmentTemplate media=\"v/$RepresentationID$/seg-$Number%03d$.m4s\" initialization=\"v/$RepresentationID$/init.mp4\" startNumber=\"1\">"
            + "<SegmentTimeline><S t=\"0\" d=\"4000\" r=\"2\"/><S d=\"2000\"/></SegmentTimeline></SegmentTemplate>"
            + "<Representation id=\"hd\" bandwidth=\"3000000\" height=\"1080\"/>"
            + "<Representation id=\"sd\" bandwidth=\"900000\" height=\"480\"/>"
            + "</AdaptationSet>"
            + "<AdaptationSet mimeType=\"audio/mp4\"><Representation id=\"a1\" bandwidth=\"128000\" codecs=\"mp4a.40.2\" audioSamplingRate=\"44100\">"
            + "<BaseURL>audio.m4a</BaseURL></Representation></AdaptationSet>"
            + "</Period></MPD>";

    @Test public void dashTimelineTemplateExpandsSegments() {
        Dash.Manifest m = Dash.parse(TIMELINE_MPD, BASE);
        assertFalse(m.live);
        assertFalse(m.drm);
        assertEquals(3, m.variants.size());
        Dash.Variant hd = m.variants.get(0);
        assertEquals("1080p", hd.label);
        assertFalse(hd.hasAudio);
        assertEquals("https://cdn.example.com/v/v/hd/init.mp4", hd.initUrl);
        assertEquals(4, hd.segments.size()); // r=2 gives 3, plus one more S
        assertEquals("https://cdn.example.com/v/v/hd/seg-001.m4s", hd.segments.get(0));
        assertEquals("https://cdn.example.com/v/v/hd/seg-004.m4s", hd.segments.get(3));
        // the second representation must inherit the same template with its own id
        assertEquals("https://cdn.example.com/v/v/sd/seg-002.m4s", m.variants.get(1).segments.get(1));
    }

    @Test public void dashAudioTrackIsFlaggedAndSingleFile() {
        Dash.Manifest m = Dash.parse(TIMELINE_MPD, BASE);
        Dash.Variant a = m.variants.get(2);
        assertTrue(a.hasAudio);
        assertEquals("https://cdn.example.com/v/audio.m4a", a.baseUrl);
        assertTrue(a.segments.isEmpty());
    }

    @Test public void dashRefusesLiveAndDrm() {
        assertTrue(Dash.parse("<MPD type=\"dynamic\"><Period/></MPD>", BASE).live);
        Dash.Manifest d = Dash.parse("<MPD type=\"static\"><Period><AdaptationSet><ContentProtection schemeIdUri=\"urn:x\"/>"
                + "<Representation id=\"r\" bandwidth=\"1\"><BaseURL>a.mp4</BaseURL></Representation></AdaptationSet></Period></MPD>", BASE);
        assertTrue(d.drm);
    }

    @Test public void dashBadXmlGivesEmptyManifest() {
        assertTrue(Dash.parse("<MPD><Period>", BASE).variants.isEmpty());
        assertTrue(Dash.parse(null, BASE).variants.isEmpty());
        assertTrue(Dash.parse("not xml at all", BASE).variants.isEmpty());
    }

    @Test public void dashSegmentListAndVariantPick() {
        String xml = "<MPD type=\"static\"><Period><AdaptationSet mimeType=\"video/mp4\">"
                + "<Representation id=\"x\" bandwidth=\"500\" height=\"360\"><SegmentList>"
                + "<Initialization sourceURL=\"i.mp4\"/><SegmentURL media=\"s1.m4s\"/><SegmentURL media=\"s2.m4s\"/>"
                + "</SegmentList></Representation></AdaptationSet></Period></MPD>";
        Dash.Manifest m = Dash.parse(xml, BASE);
        assertEquals(1, m.variants.size());
        assertEquals(2, m.variants.get(0).segments.size());
        assertEquals("https://cdn.example.com/v/i.mp4", m.variants.get(0).initUrl);
        Dash.Manifest t = Dash.parse(TIMELINE_MPD, BASE);
        assertEquals("sd", DownloadTask.pickVariant(t, "sd").id);
        assertEquals("hd", DownloadTask.pickVariant(t, null).id); // best bandwidth with video
    }

    @Test public void variantMarkerRoundTrips() {
        String u = Dash.withVariant("https://a.com/m.mpd?x=1", "hd");
        String[] s = Dash.splitVariant(u);
        assertEquals("https://a.com/m.mpd?x=1", s[0]);
        assertEquals("hd", s[1]);
        assertNull(Dash.splitVariant("https://a.com/m.mpd")[1]);
        assertEquals("https://a.com/m.mpd", Dash.withVariant("https://a.com/m.mpd", null));
    }

    @Test public void dashTemplateExpansion() {
        assertEquals("s-7-rep.m4s", Dash.expand("s-$Number$-$RepresentationID$.m4s", "rep", 7, 0));
        assertEquals("t900.m4s", Dash.expand("t$Time$.m4s", "r", 1, 900));
        assertEquals("a$b", Dash.expand("a$$b", "r", 1, 1));
    }

    // ---------------------------------------------------------------- detection + headers

    @Test public void manifestDetectionWiderThanExtension() {
        assertEquals("hls", BrowserFragment.manifestKind("https://x.com/a/master.m3u8?t=1"));
        assertEquals("hls", BrowserFragment.manifestKind("https://x.com/api/manifest?id=5&format=m3u8"));
        assertEquals("dash", BrowserFragment.manifestKind("https://x.com/vid.mpd"));
        assertEquals("dash", BrowserFragment.manifestKind("https://x.com/api/m?type=dash"));
        assertNull(BrowserFragment.manifestKind("https://x.com/page.html"));
        assertNull(BrowserFragment.manifestKind("https://x.com/api/formats"));
        assertTrue(BrowserFragment.isMediaUrl("https://x.com/v.mpd"));
        assertTrue(BrowserFragment.isMediaUrl("https://x.com/api?format=m3u8"));
        assertFalse(BrowserFragment.isMediaUrl("https://x.com/style.css"));
    }

    @Test public void sessionHeadersOnlyWhenPresent() {
        Map<String, String> h = DownloadTask.sessionHeaderMap("https://site.com/watch", "a=1; b=2");
        assertEquals("https://site.com/watch", h.get("Referer"));
        assertEquals("a=1; b=2", h.get("Cookie"));
        assertTrue(DownloadTask.sessionHeaderMap(null, null).isEmpty());
        assertTrue(DownloadTask.sessionHeaderMap("about:blank", "").isEmpty());
    }

    // ---------------------------------------------------------------- request typing + popup

    @Test public void secFetchDestGivesExactTypes() {
        String u = "https://x.com/api";
        assertEquals(FilterEngine.T_SCRIPT, FilterEngine.typeOf(u, null, null, "script", false));
        assertEquals(FilterEngine.T_STYLE, FilterEngine.typeOf(u, null, null, "style", false));
        assertEquals(FilterEngine.T_IMAGE, FilterEngine.typeOf(u, null, null, "image", false));
        assertEquals(FilterEngine.T_SUBDOC, FilterEngine.typeOf(u, null, null, "iframe", false));
        assertEquals(FilterEngine.T_MEDIA, FilterEngine.typeOf(u, null, null, "video", false));
        assertEquals(FilterEngine.T_XHR, FilterEngine.typeOf(u, null, "XMLHttpRequest", "empty", false));
        // unknown or missing header falls back to the old guess
        assertEquals(FilterEngine.T_SCRIPT, FilterEngine.typeOf("https://x.com/a.js", null, null, null, false));
        assertEquals(0, FilterEngine.typeOf(u, null, null, "empty", false));
        assertEquals(0, FilterEngine.typeOf(u, null, null, "script", true));
    }

    @Test public void popupRulesAreHonouredAndExceptionsWin() {
        FilterEngine e = new FilterEngine();
        e.addLine("||pop.example.net^$popup");
        e.addLine("||ok.example.net^$popup");
        e.addLine("@@||ok.example.net^$popup");
        e.addLine("||both.example.net^$popup,script"); // mixed types are skipped, not guessed
        assertTrue(e.popupBlocked("https://pop.example.net/x", "site.com"));
        assertFalse(e.popupBlocked("https://ok.example.net/x", "site.com"));
        assertFalse(e.popupBlocked("https://both.example.net/x", "site.com"));
        assertFalse(e.popupBlocked("https://other.com/x", "site.com"));
        // popup rules must not turn into ordinary request blocks
        assertFalse(e.shouldBlock("https://pop.example.net/a.js", "site.com", FilterEngine.T_SCRIPT));
    }

    @Test public void arabicListIsSeparateAndSwitchable() {
        FilterEngine ar = new FilterEngine();
        ar.addLine("/a3lanat/*");
        ar.addLine("###AdPlacementBetweenNews");
        FilterEngine.setArabic(ar);
        assertTrue(FilterEngine.blockedByArabic("https://news.example/a3lanat/x.gif", "news.example", 0));
        assertTrue(FilterEngine.selectorsArabic("news.example").contains("#AdPlacementBetweenNews"));
        assertTrue(FilterEngine.popupBlockedBy("https://z.com/", "p.com", false) == false);
        FilterEngine.setArabic(new FilterEngine());
        assertFalse(FilterEngine.blockedByArabic("https://news.example/a3lanat/x.gif", "news.example", 0));
    }

    // ---------------------------------------------------------------- hosts + list validation

    @Test public void hostsParserKeepsOnlyBlockLines() throws Exception {
        String hosts = "# c\n127.0.0.1 localhost\n0.0.0.0 ads.bad.com\n127.0.0.1 Track.Bad.NET\n::1 ip6\njunk\n0.0.0.0\n";
        Set<String> out = new HashSet<>();
        AdBlocker.parseHosts(new BufferedReader(new StringReader(hosts)), out);
        assertTrue(out.contains("ads.bad.com"));
        assertTrue(out.contains("track.bad.net"));
        assertFalse(out.contains("localhost"));
        assertEquals(2, out.size());
    }

    @Test public void malwareHostsMatchSubdomains() {
        AdBlocker.seedMalwareForTest("evil.example.org");
        assertTrue(AdBlocker.matchesMalware("dl.evil.example.org"));
        assertFalse(AdBlocker.matchesMalware("example.org"));
    }

    @Test public void downloadedListValidationFloors() {
        StringBuilder sb = new StringBuilder("[Adblock Plus 2.0]\n! Title: Liste AR\n");
        while (sb.length() < 30_000) sb.append("/ads/banner\n");
        byte[] mid = sb.toString().getBytes(StandardCharsets.UTF_8);
        assertFalse(RulesStore.looksLikeList(mid));         // default floor is 100 KB
        assertTrue(RulesStore.looksLikeList(mid, 20_000));  // short lists have a lower floor
        assertFalse(RulesStore.looksLikeList("<html>login</html>".getBytes(), 5));
        StringBuilder h = new StringBuilder("# Title\n");
        while (h.length() < 10_000) h.append("0.0.0.0 a.bad.com\n");
        assertTrue(RulesStore.looksLikeHosts(h.toString().getBytes(), 5_000));
        assertFalse(RulesStore.looksLikeHosts("<html>captive</html>".getBytes(), 5));
        assertFalse(RulesStore.looksLikeHosts(null, 5));
    }

    @Test public void aboutNamesEveryList() {
        assertEquals(5, AboutActivity.LIST_CREDITS.length);
        for (String[] c : AboutActivity.LIST_CREDITS) {
            assertEquals(3, c.length);
            assertFalse(c[0].isEmpty() || c[1].isEmpty() || c[2].isEmpty());
        }
    }

    // ---------------------------------------------------------------- real list files (when present)

    @Test public void realListsParseWithoutTroubleWhenPresent() throws Exception {
        File dir = new File("/tmp/lists");
        Assume.assumeTrue(dir.isDirectory());
        for (String name : new String[]{"Liste_AR.txt", "unbreak.min.txt", "privacy.min.txt", "filters.min.txt"}) {
            File f = new File(dir, name);
            Assume.assumeTrue(f.exists());
            FilterEngine e = new FilterEngine();
            long t0 = System.currentTimeMillis();
            try (BufferedReader r = new BufferedReader(new FileReader(f))) { e.addLines(r); }
            long ms = System.currentTimeMillis() - t0;
            System.out.println("LIST " + name + " network=" + e.networkRuleCount() + " cosmetic=" + e.cosmeticRuleCount() + " ms=" + ms);
            assertTrue(name, e.networkRuleCount() + e.cosmeticRuleCount() > 0);
            assertTrue(name + " parse took " + ms + " ms", ms < 20_000);
        }
        File uh = new File(dir, "uh.txt");
        Assume.assumeTrue(uh.exists());
        Set<String> out = new HashSet<>();
        try (BufferedReader r = new BufferedReader(new FileReader(uh))) { AdBlocker.parseHosts(r, out); }
        System.out.println("LIST malware hosts=" + out.size());
        assertTrue(out.size() > 500);
    }

    // ---------------------------------------------------------------- database upgrade path

    @Test public void upgradeFromV3KeepsRowsAndAddsReferer() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        java.lang.reflect.Field inst = DownloadStore.class.getDeclaredField("instance");
        inst.setAccessible(true);
        inst.set(null, null);
        File dbf = c.getDatabasePath("downloads.db");
        //noinspection ResultOfMethodCallIgnored
        dbf.getParentFile().mkdirs();
        dbf.delete();
        SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(dbf, null);
        db.execSQL("CREATE TABLE downloads(id TEXT PRIMARY KEY, url TEXT, name TEXT, kind TEXT, state TEXT,"
                + "total INTEGER, downloaded INTEGER, resumable INTEGER, error TEXT, created INTEGER, file TEXT)");
        db.execSQL("CREATE TABLE history(url TEXT PRIMARY KEY, title TEXT, visited INTEGER)");
        db.execSQL("CREATE TABLE bookmarks(url TEXT PRIMARY KEY, title TEXT, created INTEGER)");
        db.execSQL("INSERT INTO downloads VALUES('old1','https://a.com/f.mp4','f.mp4','direct','done',10,10,1,NULL,5,NULL)");
        db.setVersion(3);
        db.close();

        DownloadStore s = DownloadStore.get(c);
        DownloadStore.Item old = s.get("old1");
        assertNotNull(old);
        assertEquals("f.mp4", old.name);
        assertNull(old.referer);
        DownloadStore.Item n = new DownloadStore.Item();
        n.id = "new1"; n.url = "https://a.com/m.mpd#bpdvariant=hd"; n.kind = DownloadStore.KIND_DASH;
        n.state = DownloadStore.ST_QUEUED; n.total = -1; n.createdAt = 9; n.referer = "https://a.com/watch";
        s.insert(n);
        DownloadStore.Item back = s.get("new1");
        assertEquals("https://a.com/watch", back.referer);
        assertEquals(DownloadStore.KIND_DASH, back.kind);
        assertEquals("https://a.com/m.mpd#bpdvariant=hd", back.url);
    }
}
