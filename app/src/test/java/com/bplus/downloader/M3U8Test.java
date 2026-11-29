package com.bplus.downloader;

import org.junit.Test;
import static org.junit.Assert.*;

public class M3U8Test {

    private static final String MASTER =
            "#EXTM3U\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080\n" +
            "hd/index.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=1280x720\n" +
            "sd/index.m3u8\n";

    private static final String MEDIA =
            "#EXTM3U\n" +
            "#EXT-X-TARGETDURATION:10\n" +
            "#EXTINF:10.0,\n" +
            "seg0.ts\n" +
            "#EXTINF:10.0,\n" +
            "seg1.ts\n" +
            "#EXT-X-ENDLIST\n";

    @Test
    public void parsesMasterVariants() {
        M3U8.Playlist p = M3U8.parse(MASTER, "https://cdn.example.com/v/master.m3u8");
        assertTrue(p.isMaster);
        assertEquals(2, p.variants.size());
        assertEquals("https://cdn.example.com/v/hd/index.m3u8", p.variants.get(0).url);
        assertEquals("1920x1080", p.variants.get(0).label);
        assertEquals(5000000, p.variants.get(0).bandwidth);
        assertFalse(p.encrypted);
        assertFalse(p.live);
    }

    @Test
    public void parsesMediaPlaylistSegments() {
        M3U8.Playlist p = M3U8.parse(MEDIA, "https://cdn.example.com/v/sd/index.m3u8");
        assertFalse(p.isMaster);
        assertEquals(2, p.segments.size());
        assertEquals("https://cdn.example.com/v/sd/seg0.ts", p.segments.get(0));
        assertFalse(p.live);
    }

    @Test
    public void detectsEncrypted() {
        String enc = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:9,\ns0.ts\n#EXT-X-ENDLIST\n";
        M3U8.Playlist p = M3U8.parse(enc, "https://x.example/p.m3u8");
        assertTrue(p.encrypted);
    }

    @Test
    public void allowsKeyMethodNone() {
        String ok = "#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:9,\ns0.ts\n#EXT-X-ENDLIST\n";
        M3U8.Playlist p = M3U8.parse(ok, "https://x.example/p.m3u8");
        assertFalse(p.encrypted);
    }

    @Test
    public void detectsLiveWithoutEndlist() {
        String live = "#EXTM3U\n#EXTINF:6,\ns0.ts\n#EXTINF:6,\ns1.ts\n";
        M3U8.Playlist p = M3U8.parse(live, "https://x.example/live.m3u8");
        assertTrue(p.live);
    }

    @Test
    public void shortLabelFromResolution() {
        assertEquals("1080p", M3U8.shortLabel("1920x1080"));
        assertEquals("720p", M3U8.shortLabel("1280x720"));
        assertEquals("5000 kbps", M3U8.shortLabel("5000 kbps"));
    }
}
