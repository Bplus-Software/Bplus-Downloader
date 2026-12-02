package com.bplus.downloader;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException;
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException;
import org.schabi.newpipe.extractor.exceptions.HttpResponseException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.exceptions.PrivateContentException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * YouTube links through NewPipe Extractor. A choice is stored as a format string
 * ("v:itag" combined, "m:video+audio" merged, "a:itag" audio only) and the stream
 * links are looked up again at download time, because YouTube links expire.
 */
public final class YtResolver {

    public static final String REFERER = "https://www.youtube.com/";

    private static final String FMT_COMBINED = "v:";
    private static final String FMT_MERGED = "m:";
    private static final String FMT_AUDIO = "a:";

    /** Pauses before the 2nd and 3rd try (3 tries in total). */
    private static final long[] RETRY_DELAYS_MS = {1500L, 3000L};

    private static boolean inited = false;

    /** One choice shown to the member. title is the video's own title (set by options()). */
    public static final class Option {
        public final String label;
        public final String format;
        public final String ext;
        /** Short quality tag for the file name: "720p" or "audio". */
        public final String tag;
        public String title = "";

        Option(String label, String format, String ext, String tag) {
            this.label = label;
            this.format = format;
            this.ext = ext;
            this.tag = tag;
        }
    }

    /** Stream links for one download, looked up now. audioUrl is null unless merged. */
    public static final class Resolved {
        public final String videoUrl;
        public final String audioUrl;
        public final String ext;
        public final String title;
        public final String tag;

        Resolved(String videoUrl, String audioUrl, String ext, String title, String tag) {
            this.videoUrl = videoUrl;
            this.audioUrl = audioUrl;
            this.ext = ext;
            this.title = title;
            this.tag = tag;
        }
    }

    /**
     * Why a YouTube page could not be read. The kind is what the screen explains;
     * the English message is for logs only and is never shown to the member.
     */
    public static final class Failure extends Exception {
        public enum Kind {
            BAD_LINK, NETWORK, RATE_LIMIT, CONSENT, AGE, LIVE, PRIVATE, PAID, REGION,
            UNAVAILABLE, REFUSED, EMPTY, PARSE, OTHER
        }

        public final Kind kind;

        Failure(Kind kind, String message, Throwable cause) {
            super(message, cause);
            this.kind = kind;
        }

        /** Only passing problems are tried again; a block or a fixed page state is not. */
        boolean retryable() {
            return kind == Kind.NETWORK || kind == Kind.PARSE || kind == Kind.EMPTY || kind == Kind.OTHER;
        }
    }

    /** A stream as the option builder sees it (no links needed for that). */
    static final class Track {
        static final int COMBINED = 0, VIDEO_ONLY = 1, AUDIO = 2;
        final int kind, itag, height, bitrate;
        final String ext, codec;

        Track(int kind, int itag, int height, int bitrate, String ext, String codec) {
            this.kind = kind;
            this.itag = itag;
            this.height = height;
            this.bitrate = bitrate;
            this.ext = ext;
            this.codec = codec == null ? "" : codec.toLowerCase(Locale.ROOT);
        }
    }

    // ------------------------------------------------------------------ links

    /** Pure: the video id from a YouTube watch, shorts, live, embed or youtu.be link; null otherwise. */
    static String videoId(String url) {
        if (url == null) return null;
        try {
            URI u = new URI(url.trim());
            String scheme = u.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
            String host = u.getHost();
            if (host == null) return null;
            host = host.toLowerCase(Locale.ROOT);
            String path = u.getPath() == null ? "" : u.getPath();
            String[] seg = path.split("/");
            String id = null;
            if (host.equals("youtu.be")) {
                id = seg.length > 1 ? seg[1] : null;
            } else if (host.equals("youtube.com") || host.endsWith(".youtube.com")) {
                if (path.equals("/watch") || path.startsWith("/watch/")) {
                    id = queryParam(u.getRawQuery(), "v");
                } else if (seg.length > 2 && (seg[1].equals("shorts") || seg[1].equals("live") || seg[1].equals("embed"))) {
                    id = seg[2];
                }
            }
            return id != null && id.matches("[A-Za-z0-9_-]{5,32}") ? id : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** True for the YouTube page kinds this app can download (watch, shorts, live, embed, youtu.be). */
    public static boolean isYouTubeUrl(String url) {
        return videoId(url) != null;
    }

    /** The link the download keeps: always the plain watch form. */
    public static String canonical(String url) {
        String id = videoId(url);
        return id == null ? null : "https://www.youtube.com/watch?v=" + id;
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) return null;
        for (String part : rawQuery.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(name)) return part.substring(eq + 1);
        }
        return null;
    }

    // ------------------------------------------------------------------ extractor

    private static synchronized void init() {
        if (!inited) {
            NewPipe.init(new YtDownloader());
            inited = true;
        }
    }

    /** Looks the page up once. Throws Failure for live streams; the caller classifies the rest. */
    private static StreamInfo info(String pageUrl) throws Exception {
        init();
        String link = canonical(pageUrl);
        if (link == null) throw new Failure(Failure.Kind.BAD_LINK, "not a YouTube video link", null);
        StreamInfo info = StreamInfo.getInfo(ServiceList.YouTube, link);
        StreamType type = info.getStreamType();
        if (type == StreamType.LIVE_STREAM || type == StreamType.AUDIO_LIVE_STREAM) {
            throw new Failure(Failure.Kind.LIVE, "live stream, not supported", null);
        }
        return info;
    }

    /** Work that may be tried again: runs it, and retries passing problems after a short pause. */
    private interface Work<T> {
        T run() throws Exception;
    }

    private static <T> T withRetry(Work<T> work) throws Failure {
        for (int attempt = 0; ; attempt++) {
            Failure f;
            try {
                return work.run();
            } catch (Exception e) {
                f = classify(e);
            }
            if (!f.retryable() || attempt >= RETRY_DELAYS_MS.length) throw f;
            try {
                Thread.sleep(RETRY_DELAYS_MS[attempt]);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new Failure(Failure.Kind.OTHER, "interrupted", ie);
            }
        }
    }

    /**
     * Maps any error from the extractor to a Failure kind. The specific NewPipe types come
     * first, because some of them extend ParsingException (e.g. the bot check and the
     * unavailable-content types).
     */
    static Failure classify(Throwable e) {
        if (e instanceof Failure) return (Failure) e;
        String msg = e.getMessage() == null ? "" : e.getMessage();
        String low = msg.toLowerCase(Locale.ROOT);
        if (e instanceof ReCaptchaException) {
            return new Failure(Failure.Kind.RATE_LIMIT, "too many requests or bot check (log only)", e);
        }
        if (e instanceof SignInConfirmNotBotException) {
            return new Failure(Failure.Kind.REFUSED, "YouTube asks for sign-in to confirm not a bot (log only)", e);
        }
        if (e instanceof AgeRestrictedContentException) {
            return new Failure(Failure.Kind.AGE, "age restricted", e);
        }
        if (e instanceof PrivateContentException) {
            return new Failure(Failure.Kind.PRIVATE, "private video", e);
        }
        if (e instanceof GeographicRestrictionException) {
            return new Failure(Failure.Kind.REGION, "blocked in this country (log only): " + msg, e);
        }
        if (e instanceof ContentNotAvailableException || e instanceof AccountTerminatedException) {
            return classifyUnavailable(e, msg, low);
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof IOException) return new Failure(Failure.Kind.NETWORK, "network problem", e);
        }
        if (e instanceof HttpResponseException) return new Failure(Failure.Kind.NETWORK, "http error", e);
        if (low.contains("consent")) return new Failure(Failure.Kind.CONSENT, "consent page", e);
        if (e instanceof ParsingException || e instanceof ExtractionException) {
            return new Failure(Failure.Kind.PARSE, "page could not be parsed", e);
        }
        return new Failure(Failure.Kind.OTHER, "unexpected problem", e);
    }

    /**
     * The "not available" family. NewPipe reports YouTube's own status as
     * 'Got error STATUS: "REASON"', so the reason text decides the kind. Only an explicit
     * removal or unavailability becomes UNAVAILABLE; an unknown refusal is OTHER (tried again),
     * so the member is not told a video is gone when YouTube only refused one request.
     * The raw text stays in the Failure message for logs.
     */
    private static Failure classifyUnavailable(Throwable e, String msg, String low) {
        String reason = reasonOf(low);
        String raw = "unavailable: " + msg;
        if (reason.contains("members") || reason.contains("payment") || reason.contains("paid")
                || reason.contains("music premium")) {
            return new Failure(Failure.Kind.PAID, "paid or members-only content (log only): " + msg, e);
        }
        if (reason.contains("premiere") || reason.contains("upcoming") || reason.contains("scheduled")
                || reason.contains("live stream") || reason.contains("will begin")) {
            return new Failure(Failure.Kind.LIVE, "premiere or live page (log only): " + msg, e);
        }
        if (e instanceof AccountTerminatedException || reason.contains("terminated") || reason.contains("closed")
                || reason.contains("removed") || reason.contains("unavailable") || reason.contains("no longer")
                || reason.contains("not available") || reason.contains("has been deleted")) {
            return new Failure(Failure.Kind.UNAVAILABLE, raw, e);
        }
        return new Failure(Failure.Kind.OTHER, "YouTube refused the page without a known reason (log only): " + msg, e);
    }

    /** The text between the first pair of double quotes ('STATUS: "REASON"'), or the whole text when there are none. */
    static String reasonOf(String lowerMsg) {
        int a = lowerMsg.indexOf('"');
        int b = a < 0 ? -1 : lowerMsg.indexOf('"', a + 1);
        return a >= 0 && b > a ? lowerMsg.substring(a + 1, b) : lowerMsg;
    }

    /** Lists the choices for a YouTube page. Runs network calls: call from a worker thread. */
    public static List<Option> options(String pageUrl) throws Failure {
        return withRetry(() -> {
            StreamInfo info = info(pageUrl);
            List<Track> tracks = new ArrayList<>();
            for (VideoStream v : info.getVideoStreams()) {
                if (!v.isUrl() || v.getUrl() == null) continue;
                tracks.add(new Track(Track.COMBINED, v.getItag(), v.getHeight(), v.getBitrate(), extOf(v), v.getCodec()));
            }
            for (VideoStream v : info.getVideoOnlyStreams()) {
                if (!v.isUrl() || v.getUrl() == null) continue;
                tracks.add(new Track(Track.VIDEO_ONLY, v.getItag(), v.getHeight(), v.getBitrate(), extOf(v), v.getCodec()));
            }
            for (AudioStream a : info.getAudioStreams()) {
                if (!a.isUrl() || a.getUrl() == null) continue;
                tracks.add(new Track(Track.AUDIO, a.getItag(), 0, a.getBitrate(), extOf(a), a.getCodec()));
            }
            List<Option> out = buildOptions(tracks);
            if (out.isEmpty()) throw new Failure(Failure.Kind.EMPTY, "no downloadable links", null);
            String title = info.getName() == null ? "" : info.getName();
            for (Option o : out) o.title = title;
            return out;
        });
    }

    /** Looks up the stream links for a saved choice. Runs network calls: call from a worker thread. */
    public static Resolved resolve(String pageUrl, String format) throws Failure {
        if (format == null || format.indexOf(':') < 0) throw new Failure(Failure.Kind.BAD_LINK, "no format chosen", null);
        return withRetry(() -> {
            StreamInfo info = info(pageUrl);
            String title = info.getName() == null ? "" : info.getName();
            if (format.startsWith(FMT_MERGED)) {
                String[] p = format.substring(FMT_MERGED.length()).split("\\+");
                String v = urlOf(info, Integer.parseInt(p[0]));
                String a = urlOf(info, Integer.parseInt(p[1]));
                if (v == null || a == null) throw new Failure(Failure.Kind.EMPTY, "stream links not found", null);
                return new Resolved(v, a, "mp4", title, itagQuality(info, Integer.parseInt(p[0])));
            }
            int itag = Integer.parseInt(format.substring(format.indexOf(':') + 1));
            String url = urlOf(info, itag);
            if (url == null) throw new Failure(Failure.Kind.EMPTY, "stream link not found", null);
            String tag = format.startsWith(FMT_AUDIO) ? "audio" : itagQuality(info, itag);
            return new Resolved(url, null, extOfItag(info, itag), title, tag);
        });
    }

    /** "720p" for a video stream of this info, "" when unknown. */
    private static String itagQuality(StreamInfo info, int itag) {
        for (VideoStream v : info.getVideoStreams()) if (v.getItag() == itag) return qualityOf(v.getHeight());
        for (VideoStream v : info.getVideoOnlyStreams()) if (v.getItag() == itag) return qualityOf(v.getHeight());
        return "";
    }

    private static String urlOf(StreamInfo info, int itag) {
        for (VideoStream v : info.getVideoStreams()) if (v.getItag() == itag && v.isUrl()) return v.getUrl();
        for (VideoStream v : info.getVideoOnlyStreams()) if (v.getItag() == itag && v.isUrl()) return v.getUrl();
        for (AudioStream a : info.getAudioStreams()) if (a.getItag() == itag && a.isUrl()) return a.getUrl();
        return null;
    }

    private static String extOfItag(StreamInfo info, int itag) {
        for (VideoStream v : info.getVideoStreams()) if (v.getItag() == itag) return extOf(v);
        for (VideoStream v : info.getVideoOnlyStreams()) if (v.getItag() == itag) return extOf(v);
        for (AudioStream a : info.getAudioStreams()) if (a.getItag() == itag) return extOf(a);
        return "mp4";
    }

    private static String extOf(Stream s) {
        MediaFormat f = s.getFormat();
        if (f == null) return "mp4";
        if (f == MediaFormat.MPEG_4) return "mp4";
        if (f == MediaFormat.M4A) return "m4a";
        if (f == MediaFormat.WEBM || f == MediaFormat.WEBMA || f == MediaFormat.WEBMA_OPUS) return "webm";
        return "mp4";
    }

    // ------------------------------------------------------------------ pure part

    /**
     * Pure: the choices for a set of streams. Combined streams first (highest first), then
     * MP4 video merged with the best M4A audio (AVC video only, so the MP4 muxer can take it),
     * then audio only. Duplicate heights keep the higher bitrate.
     */
    static List<Option> buildOptions(List<Track> tracks) {
        List<Option> out = new ArrayList<>();

        List<Track> combined = new ArrayList<>();
        List<Track> videoOnly = new ArrayList<>();
        List<Track> audio = new ArrayList<>();
        for (Track t : tracks) {
            if (t.kind == Track.COMBINED) combined.add(t);
            else if (t.kind == Track.VIDEO_ONLY) videoOnly.add(t);
            else audio.add(t);
        }
        Comparator<Track> byHeightThenBitrate = (x, y) -> x.height != y.height
                ? Integer.compare(y.height, x.height) : Integer.compare(y.bitrate, x.bitrate);
        Collections.sort(combined, byHeightThenBitrate);
        for (Track t : bestPerHeight(combined)) {
            out.add(new Option("Video " + t.height + "p, with sound (" + t.ext.toUpperCase(Locale.ROOT) + ")",
                    FMT_COMBINED + t.itag, t.ext, qualityOf(t.height)));
        }

        Track bestM4a = null;
        for (Track t : audio) {
            if (t.ext.equals("m4a") && (bestM4a == null || t.bitrate > bestM4a.bitrate)) bestM4a = t;
        }
        List<Track> mp4Video = new ArrayList<>();
        for (Track t : videoOnly) if (t.ext.equals("mp4") && t.codec.startsWith("avc")) mp4Video.add(t);
        Collections.sort(mp4Video, byHeightThenBitrate);
        if (bestM4a != null) {
            for (Track t : bestPerHeight(mp4Video)) {
                out.add(new Option("Video " + t.height + "p, merged with sound (MP4)",
                        FMT_MERGED + t.itag + "+" + bestM4a.itag, "mp4", qualityOf(t.height)));
            }
        }

        Track bestWebm = null;
        for (Track t : audio) {
            if (t.ext.equals("webm") && (bestWebm == null || t.bitrate > bestWebm.bitrate)) bestWebm = t;
        }
        if (bestM4a != null) out.add(new Option("Audio only (M4A, about " + bestM4a.bitrate / 1000 + " kbps)",
                FMT_AUDIO + bestM4a.itag, "m4a", "audio"));
        if (bestWebm != null) out.add(new Option("Audio only (WebM, about " + bestWebm.bitrate / 1000 + " kbps)",
                FMT_AUDIO + bestWebm.itag, "webm", "audio"));
        return out;
    }

    /** Pure: "720p", or "" when the height is unknown. */
    static String qualityOf(int height) {
        return height > 0 ? height + "p" : "";
    }

    /** Pure: keeps the first track per height; the list must already be sorted best first. */
    private static List<Track> bestPerHeight(List<Track> sorted) {
        List<Track> out = new ArrayList<>();
        int last = -1;
        for (Track t : sorted) {
            if (t.height != last) out.add(t);
            last = t.height;
        }
        return out;
    }

    /** Pure: a safe file name from a page title ("Title - YouTube" gets its suffix removed). */
    static String fileName(String title, String ext) {
        return fileName(title, "", ext);
    }

    /** Pure: as above, plus a quality tag before the extension: "Title (720p).mp4". */
    static String fileName(String title, String tag, String ext) {
        String t = title == null ? "" : title.replaceAll("\\s+-\\s+YouTube\\s*$", "").trim();
        t = t.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (t.length() > 80) t = t.substring(0, 80).trim();
        if (t.isEmpty()) t = "youtube";
        if (tag != null && !tag.isEmpty()) t = t + " (" + tag + ")";
        return t + "." + ext;
    }

    /** Pure: the merged-download parts of a format string, for the muxer and for tests. */
    static int[] itagsOf(String format) {
        if (format.startsWith(FMT_MERGED)) {
            String[] p = format.substring(FMT_MERGED.length()).split("\\+");
            return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1])};
        }
        return new int[]{Integer.parseInt(format.substring(format.indexOf(':') + 1))};
    }
}
