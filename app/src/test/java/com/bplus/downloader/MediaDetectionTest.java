package com.bplus.downloader;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * What the download button can honestly catch: direct media file URLs and
 * HLS playlists. MSE/blob streaming (YouTube and similar) never matches.
 */
public class MediaDetectionTest {

    @Test
    public void catchesDirectFiles() {
        assertTrue(BrowserFragment.isMediaUrl("https://cdn.example.com/v/clip.mp4"));
        assertTrue(BrowserFragment.isMediaUrl("https://cdn.example.com/v/clip.MP4?token=abc"));
        assertTrue(BrowserFragment.isMediaUrl("https://cdn.example.com/v/song.mp3?x=1"));
        assertTrue(BrowserFragment.isMediaUrl("https://cdn.example.com/v/movie.webm"));
    }

    @Test
    public void catchesHlsPlaylists() {
        assertTrue(BrowserFragment.isMediaUrl("https://cdn.example.com/v/master.m3u8"));
        assertTrue(BrowserFragment.isMediaUrl("https://cdn.example.com/v/index.m3u8?sig=z"));
    }

    @Test
    public void skipsProtectedOrStreamedMedia() {
        // YouTube-style MSE playback and blob URLs: no honest direct download
        assertFalse(BrowserFragment.isMediaUrl("https://rr1.googlevideo.com/videoplayback?id=xx"));
        assertFalse(BrowserFragment.isMediaUrl("blob:https://m.youtube.com/1234"));
        assertFalse(BrowserFragment.isMediaUrl("https://m.youtube.com/watch?v=abc"));
        // DASH manifests are detected since 1.0.23 (video-only rows are labelled)
        assertTrue(BrowserFragment.isMediaUrl("https://cdn.example.com/v/manifest.mpd"));
    }
}
