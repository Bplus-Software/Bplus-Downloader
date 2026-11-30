package com.bplus.downloader;

import static org.junit.Assert.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class RulesStoreTest {
    private static final String GOOD = "{\"version\":2,\"ytAdFields\":[\"adPlacements\",\"playerAds\"],"
            + "\"ytSelectors\":[\".ytp-ad-module\"],\"filters\":[\"||x.com^\"]}";

    @Test public void acceptsGoodRules() {
        RulesStore.Yt y = RulesStore.parseRules(GOOD);
        assertNotNull(y);
        assertEquals(2, y.version);
        assertEquals(2, y.fields.size());
        assertEquals(1, y.filters.size());
    }
    @Test public void rejectsBadRules() {
        assertNull(RulesStore.parseRules("not json"));
        assertNull(RulesStore.parseRules("{}"));
        assertNull(RulesStore.parseRules("{\"version\":1,\"ytAdFields\":[],\"ytSelectors\":[]}"));
        assertNull(RulesStore.parseRules("{\"version\":1,\"ytAdFields\":[\"a b\"],\"ytSelectors\":[]}"));
        assertNull(RulesStore.parseRules("{\"version\":1,\"ytAdFields\":[\"ok\"],\"ytSelectors\":[\"a{color:red}\"]}"));
    }
    @Test public void listValidation() {
        StringBuilder sb = new StringBuilder("[Adblock Plus 2.0]\n! Title: EasyList\n");
        while (sb.length() < 120_000) sb.append("||ads.example.com^\n");
        assertTrue(RulesStore.looksLikeList(sb.toString().getBytes(StandardCharsets.UTF_8)));
        assertFalse(RulesStore.looksLikeList("<html>captive portal</html>".getBytes(StandardCharsets.UTF_8)));
        assertFalse(RulesStore.looksLikeList(null));
        byte[] big = new byte[150_000];
        assertFalse(RulesStore.looksLikeList(big));
    }

    @Test public void loadsStoredListsIntoEngine() throws Exception {
        android.content.Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        java.io.File d = new java.io.File(ctx.getFilesDir(), "rules");
        d.mkdirs();
        java.nio.file.Files.write(new java.io.File(d, "easylist.txt").toPath(),
                "[Adblock Plus 2.0]\n||ads.example.com^\n##.ad-box\n".getBytes(StandardCharsets.UTF_8));
        RulesStore.load(ctx);
        assertTrue(FilterEngine.get().shouldBlock("https://ads.example.com/a.js", "site.org"));
        assertTrue(FilterEngine.get().selectorsFor("site.org").contains(".ad-box"));
        assertNotNull(RulesStore.yt());
        assertTrue(RulesStore.yt().fields.contains("adPlacements"));
    }
}
