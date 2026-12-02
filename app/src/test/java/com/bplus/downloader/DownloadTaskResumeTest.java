package com.bplus.downloader;

import org.junit.Test;
import static org.junit.Assert.*;

public class DownloadTaskResumeTest {

    @Test
    public void resumesOnlyWhenServerSupportsRangesAndCopyIsPartial() {
        assertEquals(0, DownloadTask.resumeFrom(false, 500, 1000));
        assertEquals(0, DownloadTask.resumeFrom(true, 0, 1000));
        assertEquals(500, DownloadTask.resumeFrom(true, 500, 1000));
        assertEquals(500, DownloadTask.resumeFrom(true, 500, -1));
        // a copy that already claims to be full is not trusted: start over
        assertEquals(0, DownloadTask.resumeFrom(true, 1000, 1000));
        assertEquals(0, DownloadTask.resumeFrom(true, 1200, 1000));
    }

    @Test
    public void hlsStateParsesSegmentAndBytes() {
        long[] s = DownloadTask.parseHlsState("12,3456\n");
        assertEquals(12, s[0]);
        assertEquals(3456, s[1]);
    }

    @Test
    public void hlsStateFallsBackToStartOnBadInput() {
        assertArrayEquals(new long[]{0, 0}, DownloadTask.parseHlsState(""));
        assertArrayEquals(new long[]{0, 0}, DownloadTask.parseHlsState("7"));
        assertArrayEquals(new long[]{0, 0}, DownloadTask.parseHlsState("x,y"));
        assertArrayEquals(new long[]{0, 0}, DownloadTask.parseHlsState("-1,5"));
    }
}
