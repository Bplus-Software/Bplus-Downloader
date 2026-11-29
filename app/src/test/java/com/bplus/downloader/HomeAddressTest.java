package com.bplus.downloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class HomeAddressTest {
    @Test public void normalize() {
        assertEquals("https://example.com", Prefs.normalizeHome("example.com"));
        assertEquals("http://a.org/x", Prefs.normalizeHome(" http://a.org/x "));
        assertNull(Prefs.normalizeHome(""));
        assertNull(Prefs.normalizeHome("two words"));
        assertNull(Prefs.normalizeHome("nodot"));
        assertNull(Prefs.normalizeHome(null));
    }
}
