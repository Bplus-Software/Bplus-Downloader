package com.bplus.downloader;

import org.junit.Test;
import static org.junit.Assert.*;

public class UtilTest {

    @Test
    public void formatBytesHuman() {
        assertEquals("512 B", Util.formatBytes(512));
        assertEquals("1.0 MB", Util.formatBytes(1024 * 1024));
        assertEquals("1.5 GB", Util.formatBytes(1536L * 1024 * 1024));
        assertEquals("?", Util.formatBytes(-1));
    }

    @Test
    public void filenameFromDisposition() {
        assertEquals("movie.mp4",
                Util.guessFilename("https://x.example/get?id=1", "attachment; filename=\"movie.mp4\""));
    }

    @Test
    public void filenameFromUrlPath() {
        assertEquals("clip final.mp4",
                Util.guessFilename("https://x.example/a/clip%20final.mp4?token=9", null));
    }

    @Test
    public void filenameFallbackAndSanitize() {
        assertEquals("video.mp4", Util.guessFilename("https://x.example/", null));
        String n = Util.guessFilename("https://x.example/a/b:c*d.mp4", null);
        assertFalse(n.contains(":"));
        assertFalse(n.contains("*"));
    }

    @Test
    public void ensureExtension() {
        assertEquals("a.ts", Util.ensureExt("a", ".ts"));
        assertEquals("a.ts", Util.ensureExt("a.ts", ".ts"));
        assertEquals("a.TSx.ts", Util.ensureExt("a.TSx", ".ts"));
    }
}
