package com.bplus.downloader;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

/**
 * Plain HTTP for the YouTube extractor (NewPipe Extractor asks for pages and
 * player data through this). Uses the same user agent as the file downloads,
 * because the stream links it gets back are tied to that client.
 *
 * Keeps the cookies YouTube sets (consent and visitor cookies), so the pages
 * are read the same way a browser reads them. HTTP 429 becomes a
 * ReCaptchaException so the app can show a clear "try later" reason.
 */
public final class YtDownloader extends Downloader {

    private static final String ACCEPT_LANGUAGE = "en-US,en;q=0.9,ar;q=0.8";

    /** Cookies seen so far, by name. Shared by every request of the extractor. */
    private static final Map<String, String> COOKIES = new ConcurrentHashMap<>();

    @Override
    public Response execute(Request request) throws IOException, ReCaptchaException {
        String url = request.url();
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestMethod(request.httpMethod());
            c.setInstanceFollowRedirects(true);
            boolean hasUa = false;
            boolean hasLang = false;
            String ownCookie = null;
            Map<String, List<String>> headers = request.headers();
            if (headers != null) {
                for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                    if ("User-Agent".equalsIgnoreCase(e.getKey())) hasUa = true;
                    if ("Accept-Language".equalsIgnoreCase(e.getKey())) hasLang = true;
                    if ("Cookie".equalsIgnoreCase(e.getKey())) ownCookie = join(e.getValue());
                    if ("Cookie".equalsIgnoreCase(e.getKey())) continue;
                    for (String v : e.getValue()) c.addRequestProperty(e.getKey(), v);
                }
            }
            if (!hasUa) c.setRequestProperty("User-Agent", DownloadTask.USER_AGENT);
            if (!hasLang) c.setRequestProperty("Accept-Language", ACCEPT_LANGUAGE);
            String cookie = withStored(ownCookie);
            if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            byte[] data = request.dataToSend();
            if (data != null) {
                c.setDoOutput(true);
                try (OutputStream out = c.getOutputStream()) { out.write(data); }
            }
            int code = c.getResponseCode();
            String message = c.getResponseMessage();
            TreeMap<String, List<String>> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                if (e.getKey() != null) out.put(e.getKey(), e.getValue());
            }
            remember(out.get("Set-Cookie"));
            if (code == 429) throw new ReCaptchaException("YouTube asked to slow down (HTTP 429)", url);
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = "";
            if (in != null) {
                if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
                try (InputStream s = in) { body = readAll(s); }
            }
            return new Response(code, message == null ? "" : message, out, body, c.getURL().toString());
        } finally {
            c.disconnect();
        }
    }

    /** Adds the stored cookies that the request does not already carry by name. */
    static String withStored(String own) {
        StringBuilder sb = new StringBuilder(own == null ? "" : own);
        for (Map.Entry<String, String> e : COOKIES.entrySet()) {
            if (own != null && hasCookieNamed(own, e.getKey())) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** Stores name=value pairs from Set-Cookie headers (attributes after ';' are dropped). */
    static void remember(List<String> setCookie) {
        if (setCookie == null) return;
        for (String line : setCookie) {
            if (line == null) continue;
            String pair = line.split(";", 2)[0].trim();
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (value.isEmpty() || value.equalsIgnoreCase("deleted")) COOKIES.remove(name);
            else COOKIES.put(name, value);
        }
    }

    private static boolean hasCookieNamed(String header, String name) {
        for (String part : header.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).trim().toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private static String join(List<String> values) {
        if (values == null || values.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            if (v == null || v.isEmpty()) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(v);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) >= 0) buf.write(b, 0, n);
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }
}
