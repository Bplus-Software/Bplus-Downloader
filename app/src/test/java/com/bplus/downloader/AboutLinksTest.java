package com.bplus.downloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AboutLinksTest {
    @Test public void links() {
        assertEquals(5, AboutLinks.APPS.length);
        for (String[] a : AboutLinks.APPS) {
            assertTrue(a[1].startsWith("https://github.com/Bplus-Software/"));
        }
        assertTrue(AboutLinks.FACEBOOK.startsWith("https://"));
        assertTrue(AboutLinks.YOUTUBE.startsWith("https://"));
        assertTrue(AboutLinks.EMAIL.startsWith("mailto:"));
        assertEquals("https://github.com/Bplus-Software", AboutLinks.GITHUB_ORG);
    }
}
