package com.bplus.downloader;

import static org.junit.Assert.*;

import android.content.Context;
import org.robolectric.RuntimeEnvironment;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Upgrade path from 1.0.17 (old prefs, only the two old list files) and the new switches. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class Stage18Test {
    private File rules(Context c) {
        File d = new File(c.getFilesDir(), "rules");
        d.mkdirs();
        return d;
    }

    private void write(File f, String text) throws Exception {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(text.getBytes("UTF-8")); }
    }

    @Test public void defaultsAfterUpgrade() {
        Context c = RuntimeEnvironment.getApplication();
        Prefs.init(c);
        assertTrue(Prefs.shieldTrackers());
        assertTrue(Prefs.shieldCookies());
        assertFalse(Prefs.shieldAnnoy());
    }

    @Test public void loadWithOnlyOldFilesAndWithNewFiles() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Prefs.init(c);
        File d = rules(c);
        write(new File(d, "easylist.txt"), "[Adblock Plus 2.0]\n||ads.example.com^$script\n");
        // 1.0.17 state: no cookies.txt, no annoyances.txt
        RulesStore.load(c);
        assertTrue(FilterEngine.blockedBy("https://ads.example.com/a.js", "p.com", FilterEngine.T_SCRIPT, true, true, true, true));
        assertFalse(FilterEngine.blockedBy("https://ads.example.com/a.js", "p.com", FilterEngine.T_SCRIPT, false, true, true, true));
        // new list appears
        write(new File(d, "cookies.txt"), "[Adblock Plus 2.0]\n##.consent-banner\n");
        Prefs.shieldCookies(true);
        RulesStore.load(c);
        assertTrue(FilterEngine.selectorsFrom("p.com", true, true, true, false).contains(".consent-banner"));
        Prefs.shieldCookies(false);
        RulesStore.load(c);
        assertFalse(FilterEngine.selectorsFrom("p.com", true, true, true, false).contains(".consent-banner"));
        // corrupt annoyance file must not break the others
        write(new File(d, "annoyances.txt"), "\u0000\u0001 garbage ##{bad}\n");
        Prefs.shieldAnnoy(true);
        RulesStore.load(c);
        assertTrue(FilterEngine.blockedBy("https://ads.example.com/a.js", "p.com", FilterEngine.T_SCRIPT, true, true, true, true));
        FilterEngine.setLists(new FilterEngine(), new FilterEngine(), new FilterEngine(), new FilterEngine());
    }

    @Test public void standInsHaveRightType() {
        assertEquals("application/javascript", AdBlocker.standIn(FilterEngine.T_SCRIPT).getMimeType());
        assertEquals("text/css", AdBlocker.standIn(FilterEngine.T_STYLE).getMimeType());
        assertEquals("image/gif", AdBlocker.standIn(FilterEngine.T_IMAGE).getMimeType());
        assertEquals("text/plain", AdBlocker.standIn(0).getMimeType());
    }
}
