package com.bplus.downloader;

import static org.junit.Assert.*;

import android.content.Intent;
import android.net.Uri;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

/** Pure helper tests. The libtorrent native library cannot load in JVM tests, so no download is run here. */
@RunWith(RobolectricTestRunner.class)
public class Stage20Test {
    private static final String H = "0123456789abcdef0123456789abcdef01234567";

    @Test public void magnetHashHex() {
        assertEquals(H, TorrentManager.hashOfMagnet("magnet:?xt=urn:btih:" + H.toUpperCase() + "&dn=My+File"));
    }
    @Test public void magnetHashBase32() {
        String h = TorrentManager.hashOfMagnet("magnet:?xt=urn:btih:AERUKZ4JVPG66AJDIVTYTK6N54ASGRLH");
        assertNotNull(h);
        assertEquals(40, h.length());
        assertEquals(H, h);
    }
    @Test public void badMagnets() {
        assertNull(TorrentManager.hashOfMagnet(null));
        assertNull(TorrentManager.hashOfMagnet("http://x.com"));
        assertNull(TorrentManager.hashOfMagnet("magnet:?xt=urn:btih:zzz"));
        assertFalse(TorrentManager.validMagnet("hello"));
        assertTrue(TorrentManager.validMagnet("magnet:?xt=urn:btih:" + H));
    }
    @Test public void magnetName() {
        assertEquals("My File", TorrentManager.nameOfMagnet("magnet:?xt=urn:btih:" + H + "&dn=My%20File"));
        assertNull(TorrentManager.nameOfMagnet("magnet:?xt=urn:btih:" + H));
    }
    @Test public void torrentDetect() {
        assertTrue(TorrentManager.looksLikeTorrent("d8:announce20:http://t.example/ann4:infod4:name1:aee".getBytes()));
        assertFalse(TorrentManager.looksLikeTorrent("<html>not a torrent at all</html>".getBytes()));
        assertFalse(TorrentManager.looksLikeTorrent(null));
    }
    @Test public void uploadLabels() {
        android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
        assertEquals("50 KB/s", TorrentManager.uploadLabel(c, 50));
        assertEquals("1 MB/s", TorrentManager.uploadLabel(c, 1024));
    }
    @Test public void defaults() {
        android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
        Prefs.init(c);
        assertTrue(Prefs.torrentWifiOnly());
        assertFalse(Prefs.torrentSeed());
        assertTrue(Prefs.torrentDht());
        assertFalse(Prefs.torrentAck());
    }
    @Test public void settingsOpens() {
        Robolectric.buildActivity(SettingsActivity.class).setup().get();
    }
    @Test public void viewIntentIgnoresOthers() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        assertFalse(TorrentUi.handleIntent(a, new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/a.html"))));
        assertFalse(TorrentUi.handleIntent(a, null));
    }
}
