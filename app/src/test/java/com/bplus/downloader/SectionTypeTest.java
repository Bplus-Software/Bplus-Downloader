package com.bplus.downloader;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SectionTypeTest {
    @Test public void types() {
        assertEquals(Util.T_VIDEO, Util.typeOf("a.MP4"));
        assertEquals(Util.T_AUDIO, Util.typeOf("08.Mathasebnesh.mp3"));
        assertEquals(Util.T_APP, Util.typeOf("x.apk"));
        assertEquals(Util.T_PDF, Util.typeOf("r.pdf"));
        assertEquals(Util.T_OTHER, Util.typeOf("z.zip"));
        assertEquals(Util.T_OTHER, Util.typeOf(null));
    }
}
