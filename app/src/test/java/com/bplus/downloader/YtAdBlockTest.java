package com.bplus.downloader;

import org.junit.Test;

import static org.junit.Assert.*;

public class YtAdBlockTest {

    @Test
    public void youtubeHostsMatch() {
        assertTrue(YtAdBlock.isYouTubeHost("m.youtube.com"));
        assertTrue(YtAdBlock.isYouTubeHost("www.youtube.com"));
        assertTrue(YtAdBlock.isYouTubeHost("youtube.com"));
        assertTrue(YtAdBlock.isYouTubeHost("music.youtube.com"));
    }

    @Test
    public void otherHostsDoNotMatch() {
        assertFalse(YtAdBlock.isYouTubeHost("google.com"));
        assertFalse(YtAdBlock.isYouTubeHost("notyoutube.com"));
        assertFalse(YtAdBlock.isYouTubeHost("youtube.com.evil.example"));
        assertFalse(YtAdBlock.isYouTubeHost(null));
    }

    @Test
    public void injectAfterHeadTag() {
        String html = "<!doctype html><html><head><title>x</title></head><body>y</body></html>";
        String out = YtAdBlock.injectIntoHtml(html, "<script>S</script>");
        assertTrue(out.startsWith("<!doctype html><html><head><script>S</script>"));
        assertTrue(out.contains("<body>y</body>"));
    }

    @Test
    public void injectWithHeadAttributes() {
        String html = "<html><head lang=\"en\"><meta></head><body></body></html>";
        String out = YtAdBlock.injectIntoHtml(html, "SNIP");
        assertTrue(out.startsWith("<html><head lang=\"en\">SNIP"));
    }

    @Test
    public void injectPrependsWithoutHead() {
        String out = YtAdBlock.injectIntoHtml("<div>bare</div>", "SNIP");
        assertEquals("SNIP<div>bare</div>", out);
    }

    @Test
    public void stripAdKeysRenamesAdFields() {
        String json = "{\"videoDetails\":{\"id\":\"x\"},\"adPlacements\":[{\"a\":1}]," +
                "\"playerAds\":[],\"adSlots\":{},\"adBreakHeartbeatParams\":\"h\"}";
        String out = YtAdBlock.stripAdKeys(json);
        assertFalse(out.contains("\"adPlacements\""));
        assertFalse(out.contains("\"playerAds\""));
        assertFalse(out.contains("\"adSlots\""));
        assertFalse(out.contains("\"adBreakHeartbeatParams\""));
        assertTrue(out.contains("\"videoDetails\""));
        assertTrue(out.contains("\"no_ads\""));
    }

    @Test
    public void stripAdKeysLeavesCleanJsonUntouched() {
        String json = "{\"videoDetails\":{\"id\":\"x\"},\"playabilityStatus\":{\"status\":\"OK\"}}";
        assertEquals(json, YtAdBlock.stripAdKeys(json));
    }

    @Test
    public void stripAdKeysDoesNotTouchPartialMatches() {
        String json = "{\"myAdPlacementsNote\":1}";
        assertEquals(json, YtAdBlock.stripAdKeys(json));
    }
}
