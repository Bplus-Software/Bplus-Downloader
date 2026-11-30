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
        FilterEngine f = e("||a.com^$script", "/regex[0-9]/", "||b.com^$redirect=noop.js", "||c.com^$removeparam=x");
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
}
