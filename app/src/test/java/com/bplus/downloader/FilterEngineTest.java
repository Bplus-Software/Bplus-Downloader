package com.bplus.downloader;

import static org.junit.Assert.*;
import org.junit.Test;

public class FilterEngineTest {
    private FilterEngine e(String... lines) {
        FilterEngine f = new FilterEngine();
        for (String l : lines) f.addLine(l);
        return f;
    }

    @Test public void hostAnchor() {
        FilterEngine f = e("||ads.example.com^");
        assertTrue(f.shouldBlock("https://ads.example.com/x.js", "site.com"));
        assertTrue(f.shouldBlock("https://sub.ads.example.com/x.js", "site.com"));
        assertFalse(f.shouldBlock("https://example.com/x.js", "site.com"));
        assertFalse(f.shouldBlock("https://notads.example.com.evil.net/x", "site.com"));
    }
    @Test public void pathRuleAndSeparator() {
        FilterEngine f = e("||youtube.com/api/stats/ads^", "/banner/*/img^");
        assertTrue(f.shouldBlock("https://m.youtube.com/api/stats/ads?x=1", "m.youtube.com"));
        assertFalse(f.shouldBlock("https://m.youtube.com/api/stats/adsense", "m.youtube.com"));
        assertTrue(f.shouldBlock("https://a.com/banner/300/img?x", "a.com"));
    }
    @Test public void exceptionWins() {
        FilterEngine f = e("||cdn.example.com^", "@@||cdn.example.com/ok/");
        assertTrue(f.shouldBlock("https://cdn.example.com/bad.js", "a.com"));
        assertFalse(f.shouldBlock("https://cdn.example.com/ok/a.js", "a.com"));
    }
    @Test public void thirdPartyOption() {
        FilterEngine f = e("||tracker.com^$third-party");
        assertTrue(f.shouldBlock("https://tracker.com/p.gif", "news.com"));
        assertFalse(f.shouldBlock("https://tracker.com/p.gif", "www.tracker.com"));
    }
    @Test public void domainOption() {
        FilterEngine f = e("/adframe.$domain=a.com|~b.a.com");
        assertTrue(f.shouldBlock("https://x.net/adframe.html", "a.com"));
        assertFalse(f.shouldBlock("https://x.net/adframe.html", "b.a.com"));
        assertFalse(f.shouldBlock("https://x.net/adframe.html", "c.com"));
    }
    @Test public void unsupportedAreSkipped() {
        FilterEngine f = e("||a.com^$popup", "/regex[0-9]/", "||b.com^$redirect=noop.js", "||c.com^$removeparam=x", "||d.com^$document");
        assertEquals(0, f.networkRuleCount());
        assertFalse(f.shouldBlock("https://a.com/x.js", "z.com"));
    }
    @Test public void neverBlocksVideoBytes() {
        FilterEngine f = e("||googlevideo.com^");
        assertFalse(f.shouldBlock("https://rr1.googlevideo.com/videoplayback?id=1", "m.youtube.com"));
        assertTrue(f.shouldBlock("https://rr1.googlevideo.com/other", "m.youtube.com"));
    }
    @Test public void cosmetic() {
        FilterEngine f = e("##.ad-banner", "site.com##div.promo", "~x.com##.no", "a.com#?#.proc", "b.com##.x:has-text(ad)", "##{bad}");
        assertTrue(f.selectorsFor("site.com").contains(".ad-banner"));
        assertTrue(f.selectorsFor("www.site.com").contains("div.promo"));
        assertFalse(f.selectorsFor("other.com").contains("div.promo"));
        assertEquals(2, f.cosmeticRuleCount());
    }
    @Test public void realWorldLines() {
        FilterEngine f = e("! comment", "[Adblock Plus 2.0]", "||doubleclick.net^$third-party",
                "&adurl=", "-ad-banner-", "|http://ads.$script", ".com/ads/*$image");
        assertTrue(f.shouldBlock("https://doubleclick.net/x", "a.com"));
        assertTrue(f.shouldBlock("https://a.com/x?y=1&adurl=zz", "a.com"));
        assertTrue(f.shouldBlock("https://a.com/img-ad-banner-1.png", "a.com"));
        assertFalse(f.shouldBlock("not a url", "a.com"));
    }
    @Test public void baseDomain() {
        assertEquals("example.co.uk", FilterEngine.baseDomain("a.b.example.co.uk"));
        assertEquals("youtube.com", FilterEngine.baseDomain("m.youtube.com"));
    }

    @Test public void typeOptions() {
        FilterEngine f = e("||x.com^$script", "||y.com^$image,third-party", "||z.com^$~image");
        int js = FilterEngine.typeOf("https://x.com/a.js", null, null, false);
        int img = FilterEngine.typeOf("https://x.com/a.png", null, null, false);
        assertEquals(FilterEngine.T_SCRIPT, js);
        assertTrue(f.shouldBlock("https://x.com/a.js", "p.com", js));
        assertFalse(f.shouldBlock("https://x.com/a.png", "p.com", img));
        assertFalse("unknown type: a typed rule does not apply", f.shouldBlock("https://x.com/a", "p.com", 0));
        assertTrue(f.shouldBlock("https://y.com/i.png", "p.com", img));
        assertFalse(f.shouldBlock("https://z.com/i.png", "p.com", img));
        assertTrue(f.shouldBlock("https://z.com/i.js", "p.com", js));
    }
    @Test public void typeGuess() {
        assertEquals(FilterEngine.T_STYLE, FilterEngine.typeOf("https://a.com/x?y=1", "text/css,*/*;q=0.1", null, false));
        assertEquals(FilterEngine.T_XHR, FilterEngine.typeOf("https://a.com/api", "*/*", "XMLHttpRequest", false));
        assertEquals(FilterEngine.T_SUBDOC, FilterEngine.typeOf("https://a.com/frame", "text/html,application/xhtml+xml", null, false));
        assertEquals(0, FilterEngine.typeOf("https://a.com/x", "*/*", null, false));
        assertEquals(0, FilterEngine.typeOf("https://a.com/x.js", null, null, true));
    }
    @Test public void cosmeticException() {
        FilterEngine f = e("##.cookie-bar", "a.com#@#.cookie-bar");
        assertTrue(f.selectorsFor("b.com").contains(".cookie-bar"));
        assertFalse(f.selectorsFor("www.a.com").contains(".cookie-bar"));
    }
    @Test public void listsSwitches() {
        FilterEngine ads = e("||ad.com^"), pr = e("||trk.com^"), ck = e("##.consent"), an = e("##.promo");
        FilterEngine.setLists(ads, pr, ck, an);
        assertTrue(FilterEngine.blockedBy("https://trk.com/p", "s.com", 0, true, true, true, false));
        assertFalse(FilterEngine.blockedBy("https://trk.com/p", "s.com", 0, true, false, true, false));
        assertTrue(FilterEngine.selectorsFrom("s.com", true, true, true, false).contains(".consent"));
        assertFalse(FilterEngine.selectorsFrom("s.com", true, true, false, false).contains(".consent"));
        assertFalse(FilterEngine.selectorsFrom("s.com", true, true, true, false).contains(".promo"));
        FilterEngine.setLists(new FilterEngine(), new FilterEngine(), new FilterEngine(), new FilterEngine());
    }
}
