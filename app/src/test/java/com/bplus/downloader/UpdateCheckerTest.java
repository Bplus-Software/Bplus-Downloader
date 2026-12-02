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

    @Test
    public void onlyHttpsGithubUrlsAreTrusted() {
        assertTrue(UpdateChecker.isTrustedUrl(
                "https://github.com/Bplus-Software/Bplus-Downloader/releases/download/v1/app.apk"));
        assertTrue(UpdateChecker.isTrustedUrl("https://objects.githubusercontent.com/x/app.apk"));
        assertFalse(UpdateChecker.isTrustedUrl("http://github.com/x/app.apk"));
        assertFalse(UpdateChecker.isTrustedUrl("https://evil.example.com/app.apk"));
        assertFalse(UpdateChecker.isTrustedUrl("https://github.com.evil.example/app.apk"));
        assertFalse(UpdateChecker.isTrustedUrl("file:///data/app.apk"));
        assertFalse(UpdateChecker.isTrustedUrl(""));
        assertFalse(UpdateChecker.isTrustedUrl(null));
    }

    @Test
    public void onlyThisAppsApksAreConsidered() {
        assertTrue(UpdateChecker.isOwnApk("Bplus-Browser-1.0.24-debug.apk"));
        assertTrue(UpdateChecker.isOwnApk("bplus-browser-1.0.25.apk"));
        assertFalse(UpdateChecker.isOwnApk("Bplus-Downloader-1.0.23-debug.apk"));
        assertFalse(UpdateChecker.isOwnApk("bplus-downloader-1.0.21.apk"));
        assertFalse(UpdateChecker.isOwnApk("SHA256SUMS.txt"));
        assertFalse(UpdateChecker.isOwnApk(null));
    }

    @Test
    public void findsChecksumForTheNamedApk() {
        String h1 = "a7c9edf2ccc3dffbce08ad4eb2dbc977e2fdc2c9b6b441f4a73495164fec2191";
        String h2 = "0000000000000000000000000000000000000000000000000000000000000001";
        String sums = h1 + "  bplus-downloader-1.0.10.apk\r\n" + h2 + " *other.apk\n";
        assertEquals(h1, UpdateChecker.findSha256(sums, "bplus-downloader-1.0.10.apk"));
        assertEquals(h2, UpdateChecker.findSha256(sums, "other.apk"));
        assertNull(UpdateChecker.findSha256(sums, "missing.apk"));
        assertNull(UpdateChecker.findSha256("nothex  bplus-downloader-1.0.10.apk", "bplus-downloader-1.0.10.apk"));
        assertNull(UpdateChecker.findSha256(null, "x.apk"));
    }

    @Test
    public void checksumCaseIsNormalised() {
        String upper = "A7C9EDF2CCC3DFFBCE08AD4EB2DBC977E2FDC2C9B6B441F4A73495164FEC2191";
        assertEquals(upper.toLowerCase(java.util.Locale.US),
                UpdateChecker.findSha256(upper + "  app.apk", "app.apk"));
    }

    @Test
    public void signersMustMatchExactly() {
        assertTrue(UpdateChecker.sameSigners(new String[]{"aa"}, new String[]{"aa"}));
        assertFalse(UpdateChecker.sameSigners(new String[]{"aa"}, new String[]{"bb"}));
        assertFalse(UpdateChecker.sameSigners(new String[]{"aa"}, new String[]{"aa", "bb"}));
        assertFalse(UpdateChecker.sameSigners(new String[0], new String[0]));
        assertFalse(UpdateChecker.sameSigners(null, new String[]{"aa"}));
    }
    @Test
    public void releaseTagsMapToTheirVersion() {
        assertEquals("1.0.26", UpdateChecker.releaseVersion("v1.0.26-test"));
        assertEquals("1.0.27", UpdateChecker.releaseVersion("v1.0.27-test"));
        assertEquals("1.0.27", UpdateChecker.releaseVersion("V1.0.27"));
        assertEquals("1.0.27", UpdateChecker.releaseVersion("1.0.27+build5"));
        assertEquals("1.0.26", UpdateChecker.releaseVersion("1.0.26"));
        assertNull(UpdateChecker.releaseVersion("nightly"));
        assertNull(UpdateChecker.releaseVersion("v"));
        assertNull(UpdateChecker.releaseVersion(""));
        assertNull(UpdateChecker.releaseVersion(null));
    }

    @Test
    public void offersOnlyReleasesNewerThanTheInstalledVersion() {
        // the -test pre-release of the next version is newer
        assertTrue(UpdateChecker.isNewerRelease("v1.0.27-test", "1.0.26"));
        assertTrue(UpdateChecker.isNewerRelease("v1.0.10", "1.0.9"));
        // the same version, or an older one, is not offered
        assertFalse(UpdateChecker.isNewerRelease("v1.0.26-test", "1.0.26"));
        assertFalse(UpdateChecker.isNewerRelease("v1.0.27-test", "1.0.27"));
        assertFalse(UpdateChecker.isNewerRelease("v1.0.25-test", "1.0.26"));
        // no usable version on either side is never offered
        assertFalse(UpdateChecker.isNewerRelease("nightly", "1.0.26"));
        assertFalse(UpdateChecker.isNewerRelease("v1.0.27-test", null));
        assertFalse(UpdateChecker.isNewerRelease(null, "1.0.26"));
    }

    @Test
    public void checksumFileMustBeSha256Sums() {
        assertTrue(UpdateChecker.isSumsName("SHA256SUMS.txt"));
        assertTrue(UpdateChecker.isSumsName("SHA256SUMS-1.0.27.txt"));
        assertFalse(UpdateChecker.isSumsName("SHA256SUMS"));
        assertFalse(UpdateChecker.isSumsName("sha256sums.sig"));
        assertFalse(UpdateChecker.isSumsName("Bplus-Browser-1.0.27-debug.apk"));
        assertFalse(UpdateChecker.isSumsName(null));
    }

    @Test
    public void ciFileNamesAreAcceptedByTheChecker() {
        String apk = "Bplus-Browser-1.0.27-debug.apk";
        assertTrue(UpdateChecker.isOwnApk(apk));
        assertTrue(UpdateChecker.isSumsName("SHA256SUMS.txt"));
        String h = "a7c9edf2ccc3dffbce08ad4eb2dbc977e2fdc2c9b6b441f4a73495164fec2191";
        // the line that sha256sum writes: hash, two spaces, file name
        assertEquals(h, UpdateChecker.findSha256(h + "  " + apk + "\n", apk));
    }
}
