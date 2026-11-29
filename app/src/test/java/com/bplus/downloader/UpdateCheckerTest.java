package com.bplus.downloader;

import org.junit.Test;
import static org.junit.Assert.*;

public class UpdateCheckerTest {

    @Test
    public void versionComparison() {
        assertTrue(UpdateChecker.compareVersions("1.0.1", "1.0.0") > 0);
        assertTrue(UpdateChecker.compareVersions("1.0.0", "1.0.1") < 0);
        assertEquals(0, UpdateChecker.compareVersions("1.0.0", "1.0.0"));
        assertTrue(UpdateChecker.compareVersions("1.1", "1.0.9") > 0);
        assertTrue(UpdateChecker.compareVersions("2.0", "1.9.9") > 0);
        assertEquals(0, UpdateChecker.compareVersions("1.0", "1.0.0"));
    }
}
