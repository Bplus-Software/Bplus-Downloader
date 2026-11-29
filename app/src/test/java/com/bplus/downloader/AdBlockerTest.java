package com.bplus.downloader;

import org.junit.Test;
import static org.junit.Assert.*;

public class AdBlockerTest {

    @Test
    public void matchesHostAndSubdomains() {
        AdBlocker.seedForTest("ads.example.com", "tracker.net");
        assertTrue(AdBlocker.matchesBlocked("ads.example.com"));
        assertTrue(AdBlocker.matchesBlocked("cdn.ads.example.com"));
        assertTrue(AdBlocker.matchesBlocked("deep.cdn.ads.example.com"));
        assertFalse(AdBlocker.matchesBlocked("example.com"));
        assertFalse(AdBlocker.matchesBlocked("nottracker.net"));
        assertFalse(AdBlocker.matchesBlocked(""));
    }
}
