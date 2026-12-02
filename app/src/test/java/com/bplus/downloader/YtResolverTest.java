package com.bplus.downloader;

import org.junit.Test;
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.exceptions.PrivateContentException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class YtResolverTest {

    @Test
    public void extraParamsAndOtherHostsStillGiveTheVideo() {
        assertEquals("dQw4w9WgXcQ", YtResolver.videoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PL123abc&index=3"));
        assertEquals("dQw4w9WgXcQ", YtResolver.videoId("https://www.youtube.com/watch?list=PL123abc&v=dQw4w9WgXcQ"));
        assertEquals("dQw4w9WgXcQ", YtResolver.videoId("https://m.youtube.com/watch?v=dQw4w9WgXcQ&t=42s"));
        assertEquals("abcDEF12345", YtResolver.videoId("https://www.youtube.com/shorts/abcDEF12345?feature=share"));
        assertEquals("abcDEF12345", YtResolver.videoId("  https://youtu.be/abcDEF12345  "));
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                YtResolver.canonical("https://m.youtube.com/watch?v=dQw4w9WgXcQ&list=PL1&t=9"));
        assertEquals("https://www.youtube.com/watch?v=abcDEF12345",
                YtResolver.canonical("https://www.youtube.com/shorts/abcDEF12345?feature=share"));
    }

    @Test
    public void errorsMapToReasons() {
        assertEquals(YtResolver.Failure.Kind.RATE_LIMIT,
                YtResolver.classify(new ReCaptchaException("x", "https://www.youtube.com/watch?v=abcDEF12345")).kind);
        assertEquals(YtResolver.Failure.Kind.REFUSED,
                YtResolver.classify(new SignInConfirmNotBotException("sign in to confirm you're not a bot")).kind);
        assertEquals(YtResolver.Failure.Kind.AGE,
                YtResolver.classify(new AgeRestrictedContentException("age")).kind);
        assertEquals(YtResolver.Failure.Kind.PRIVATE,
                YtResolver.classify(new PrivateContentException("private")).kind);
        assertEquals(YtResolver.Failure.Kind.LIVE,
                YtResolver.classify(new ContentNotAvailableException("This premiere starts soon")).kind);
        assertEquals(YtResolver.Failure.Kind.UNAVAILABLE,
                YtResolver.classify(new ContentNotAvailableException("removed")).kind);
        assertEquals(YtResolver.Failure.Kind.NETWORK,
                YtResolver.classify(new IOException("unreachable")).kind);
        assertEquals(YtResolver.Failure.Kind.CONSENT,
                YtResolver.classify(new ParsingException("Please accept the consent form")).kind);
        assertEquals(YtResolver.Failure.Kind.PARSE,
                YtResolver.classify(new ParsingException("unexpected layout")).kind);
        assertEquals(YtResolver.Failure.Kind.OTHER,
                YtResolver.classify(new IllegalStateException("boom")).kind);
    }

    @Test
    public void reasonTextDecidesUnavailableKinds() {
        assertEquals(YtResolver.Failure.Kind.UNAVAILABLE,
                YtResolver.classify(new ContentNotAvailableException("Got error: \"Video unavailable\"")).kind);
        assertEquals(YtResolver.Failure.Kind.UNAVAILABLE,
                YtResolver.classify(new ContentNotAvailableException("Got error: \"This video has been removed by the uploader\"")).kind);
        assertEquals(YtResolver.Failure.Kind.PAID,
                YtResolver.classify(new ContentNotAvailableException("Got error: \"This video is available to this channel's members\"")).kind);
        assertEquals(YtResolver.Failure.Kind.PAID,
                YtResolver.classify(new ContentNotAvailableException("Got error: \"Music Premium members only\"")).kind);
        assertEquals(YtResolver.Failure.Kind.LIVE,
                YtResolver.classify(new ContentNotAvailableException("Got error: \"This live stream will begin soon\"")).kind);
        // an unknown refusal is not called "not available": it is tried again as OTHER
        YtResolver.Failure unknown = YtResolver.classify(new ContentNotAvailableException("Got error: \"WEIRD_STATE\""));
        assertEquals(YtResolver.Failure.Kind.OTHER, unknown.kind);
        assertTrue(unknown.retryable());
        assertEquals("WEIRD_STATE", YtResolver.reasonOf("got error: \"weird_state\"").toUpperCase(java.util.Locale.ROOT));
    }

    @Test
    public void onlyPassingProblemsAreRetried() {
        assertTrue(YtResolver.classify(new IOException("x")).retryable());
        assertTrue(YtResolver.classify(new ParsingException("x")).retryable());
        assertFalse(YtResolver.classify(new ReCaptchaException("x", "u")).retryable());
        assertFalse(YtResolver.classify(new AgeRestrictedContentException("x")).retryable());
        assertFalse(YtResolver.classify(new ContentNotAvailableException("removed")).retryable());
    }

    @Test
    public void cookiesKeepTheirNamesAndDoNotDuplicate() {
        YtDownloader.remember(Arrays.asList("VISITOR_INFO1_LIVE=abc123; Path=/; Secure", "SOCS=CAI; Path=/; Domain=.youtube.com"));
        String stored = YtDownloader.withStored(null);
        assertTrue(stored, stored.contains("VISITOR_INFO1_LIVE=abc123"));
        assertTrue(stored, stored.contains("SOCS=CAI"));
        String merged = YtDownloader.withStored("SOCS=CAE=");
        assertTrue(merged, merged.startsWith("SOCS=CAE="));
        assertFalse(merged, merged.contains("SOCS=CAI"));
        assertTrue(merged, merged.contains("VISITOR_INFO1_LIVE=abc123"));
        YtDownloader.remember(Arrays.asList("VISITOR_INFO1_LIVE=deleted; Path=/"));
        assertFalse(YtDownloader.withStored(null).contains("VISITOR_INFO1_LIVE"));
    }

    @Test
    public void videoIdFromWatchShortsAndShortLinks() {
        assertEquals("dQw4w9WgXcQ", YtResolver.videoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertEquals("dQw4w9WgXcQ", YtResolver.videoId("https://www.youtube.com/watch?feature=x&v=dQw4w9WgXcQ&t=10"));
        assertEquals("dQw4w9WgXcQ", YtResolver.videoId("https://m.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertEquals("abcDEF12345", YtResolver.videoId("https://www.youtube.com/shorts/abcDEF12345"));
        assertEquals("abcDEF12345", YtResolver.videoId("https://youtu.be/abcDEF12345?si=xyz"));
        assertEquals("abcDEF12345", YtResolver.videoId("https://www.youtube.com/live/abcDEF12345"));
    }

    @Test
    public void videoIdRejectsOtherPages() {
        assertNull(YtResolver.videoId("https://www.youtube.com/"));
        assertNull(YtResolver.videoId("https://www.youtube.com/results?search_query=x"));
        assertNull(YtResolver.videoId("https://www.youtube.com/watch?v=bad<id>"));
        assertNull(YtResolver.videoId("https://example.com/watch?v=dQw4w9WgXcQ"));
        assertNull(YtResolver.videoId("ftp://youtu.be/abcDEF12345"));
        assertNull(YtResolver.videoId(null));
        assertFalse(YtResolver.isYouTubeUrl("https://youtube.com.evil.example/watch?v=dQw4w9WgXcQ"));
    }

    @Test
    public void canonicalIsPlainWatchLink() {
        assertEquals("https://www.youtube.com/watch?v=abcDEF12345",
                YtResolver.canonical("https://youtu.be/abcDEF12345?si=q"));
        assertNull(YtResolver.canonical("https://www.youtube.com/"));
    }

    @Test
    public void fileNameIsSafe() {
        assertEquals("My video.mp4", YtResolver.fileName("My video - YouTube", "mp4"));
        assertEquals("a_b_c.m4a", YtResolver.fileName("a/b:c", "m4a"));
        assertEquals("youtube.webm", YtResolver.fileName("", "webm"));
        assertEquals("youtube.mp4", YtResolver.fileName(null, "mp4"));
        String longTitle = new String(new char[200]).replace('\0', 'x');
        assertEquals(80 + 4, YtResolver.fileName(longTitle, "mp4").length());
    }

    @Test
    public void fileNameAddsQualityTag() {
        assertEquals("My video (720p).mp4", YtResolver.fileName("My video - YouTube", "720p", "mp4"));
        assertEquals("My video (audio).m4a", YtResolver.fileName("My video", "audio", "m4a"));
        assertEquals("My video.mp4", YtResolver.fileName("My video", "", "mp4"));
        assertEquals("My video.mp4", YtResolver.fileName("My video", null, "mp4"));
        assertEquals("youtube (360p).mp4", YtResolver.fileName("", "360p", "mp4"));
        assertEquals("My video.mp4", YtResolver.fileName("My video", "mp4"));
    }

    @Test
    public void qualityOfHeight() {
        assertEquals("720p", YtResolver.qualityOf(720));
        assertEquals("", YtResolver.qualityOf(0));
    }

    @Test
    public void itagsOfFormats() {
        assertArrayEquals(new int[]{18}, YtResolver.itagsOf("v:18"));
        assertArrayEquals(new int[]{140}, YtResolver.itagsOf("a:140"));
        assertArrayEquals(new int[]{137, 140}, YtResolver.itagsOf("m:137+140"));
    }

    private static YtResolver.Track t(int kind, int itag, int height, int bitrate, String ext, String codec) {
        return new YtResolver.Track(kind, itag, height, bitrate, ext, codec);
    }

    @Test
    public void buildOptionsOrdersAndDeduplicates() {
        List<YtResolver.Track> tracks = java.util.Arrays.asList(
                t(YtResolver.Track.COMBINED, 18, 360, 500000, "mp4", "avc1.42001E"),
                t(YtResolver.Track.COMBINED, 22, 720, 2000000, "mp4", "avc1.64001F"),
                t(YtResolver.Track.COMBINED, 23, 720, 1000000, "mp4", "avc1.64001F"),
                t(YtResolver.Track.VIDEO_ONLY, 137, 1080, 4000000, "mp4", "avc1.640028"),
                t(YtResolver.Track.VIDEO_ONLY, 248, 1080, 3000000, "webm", "vp9"),
                t(YtResolver.Track.AUDIO, 140, 0, 128000, "m4a", "mp4a.40.2"),
                t(YtResolver.Track.AUDIO, 251, 0, 130000, "webm", "opus"));
        List<YtResolver.Option> out = YtResolver.buildOptions(tracks);
        assertEquals(5, out.size());
        assertEquals("v:22", out.get(0).format);            // 720p, higher bitrate kept
        assertEquals("v:18", out.get(1).format);            // 360p
        assertEquals("m:137+140", out.get(2).format);       // 1080p merged with best m4a
        assertEquals("mp4", out.get(2).ext);
        assertEquals("a:140", out.get(3).format);           // audio M4A
        assertEquals("m4a", out.get(3).ext);
        assertEquals("a:251", out.get(4).format);           // audio WebM
        assertEquals("webm", out.get(4).ext);
    }

    @Test
    public void noMergedChoiceWithoutM4aAudio() {
        List<YtResolver.Track> tracks = java.util.Arrays.asList(
                t(YtResolver.Track.VIDEO_ONLY, 137, 1080, 4000000, "mp4", "avc1.640028"),
                t(YtResolver.Track.AUDIO, 251, 0, 130000, "webm", "opus"));
        List<YtResolver.Option> out = YtResolver.buildOptions(tracks);
        assertEquals(1, out.size());
        assertEquals("a:251", out.get(0).format);
    }

    @Test
    public void vp9VideoOnlyIsNotMerged() {
        List<YtResolver.Track> tracks = java.util.Arrays.asList(
                t(YtResolver.Track.VIDEO_ONLY, 248, 1080, 3000000, "webm", "vp9"),
                t(YtResolver.Track.AUDIO, 140, 0, 128000, "m4a", "mp4a.40.2"));
        List<YtResolver.Option> out = YtResolver.buildOptions(tracks);
        assertEquals(1, out.size());                        // only the audio choice, no merged one
        assertEquals("a:140", out.get(0).format);
    }
}
