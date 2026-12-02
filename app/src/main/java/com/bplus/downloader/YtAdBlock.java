package com.bplus.downloader;

import android.content.Context;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * YouTube content blocking. The page's own main-frame HTML is fetched and the
 * blocker script + cosmetic CSS are injected at the top, so they run before the
 * site's scripts. Player-API responses are cleaned in-page by the script.
 * Content filtering only: no DRM, login or protection bypass.
 */
public class YtAdBlock {

    private static String js;
    private static String css;

    private static synchronized void loadAssets(Context ctx) {
        if (js != null) return;
        js = readAsset(ctx, "yt_block.js");
        css = readAsset(ctx, "yt_block.css");
    }

    private static String readAsset(Context ctx, String name) {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** Hosts where the YouTube blocker pack applies. */
    static boolean isYouTubeHost(String host) {
        if (host == null) return false;
        host = host.toLowerCase(Locale.US);
        return host.equals("m.youtube.com") || host.equals("www.youtube.com")
                || host.equals("youtube.com") || host.equals("music.youtube.com");
    }

    /** Should we intercept this request to inject the blocker into the HTML? */
    public static boolean shouldInject(WebResourceRequest req) {
        if (req == null || !req.isForMainFrame()) return false;
        if (!"GET".equalsIgnoreCase(req.getMethod())) return false;
        String host = req.getUrl().getHost();
        return isYouTubeHost(host);
    }

    /** Pure: insert the snippet right after <head...> if present, else prepend. */
    static String injectIntoHtml(String html, String snippet) {
        String lower = html.toLowerCase(Locale.US);
        int head = lower.indexOf("<head");
        if (head >= 0) {
            int close = lower.indexOf('>', head);
            if (close >= 0) {
                return html.substring(0, close + 1) + snippet + html.substring(close + 1);
            }
        }
        return snippet + html;
    }

    /** JS + CSS as one snippet for in-page injection via evaluateJavascript. */
    public static String snippet(Context ctx) {
        loadAssets(ctx);
        return "<style>" + css + "</style><script>" + js + "</script>";
    }

    private static String cosJs;

    /** Cosmetic-filter script (all sites, document start). */
    public static synchronized String cosmeticScript(Context ctx) {
        if (cosJs == null) cosJs = readAsset(ctx, "cosmetic.js");
        return cosJs;
    }

    /** Script only (for evaluateJavascript after load, e.g. SPA navigations). */
    public static String script(Context ctx) {
        loadAssets(ctx);
        return js;
    }

    /**
     * Pure: YouTube ad endpoints (ad pages, ad stats, mid-roll info, ad tiers).
     * Only youtube.com hosts are matched. Video bytes (googlevideo) are never
     * matched, because an ad segment cannot be told apart from video there.
     */
    static boolean isYtAdRequest(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.US);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        String host = FilterEngine.hostOf(lower);
        if (!(host.equals("youtube.com") || host.endsWith(".youtube.com"))) return false;
        int q = lower.indexOf('?');
        String rest = lower.substring(lower.indexOf("://") + 3);
        int slash = rest.indexOf('/');
        String path = slash < 0 ? "/" : rest.substring(slash);
        int pq = path.indexOf('?');
        if (pq >= 0) path = path.substring(0, pq);
        if (path.startsWith("/pagead/") || path.startsWith("/api/stats/ads")
                || path.startsWith("/get_midroll")) return true;
        if (q < 0) return false;
        String query = "&" + lower.substring(q + 1);
        return query.contains("&ctier=") || query.contains("&adformat=");
    }

    /** Pure: rename YouTube's ad fields in JSON/HTML text so the player ignores them. */
    static String stripAdKeys(String text) {
        return text.replaceAll(
                "\\\"(adPlacements|adSlots|playerAds|adBreakHeartbeatParams|adBreakParams)\\\"",
                "\\\"no_ads\\\"");
    }

    /**
     * Fetch the main-frame HTML with the page's own cookies/headers and return
     * it with the blocker injected and ad fields stripped. Follows redirects
     * itself (a locale/consent redirect must not skip the injection). Runs on a
     * background thread (WebView calls shouldInterceptRequest off the main thread).
     */
    public static WebResourceResponse fetchAndInject(WebResourceRequest req, Context ctx) {
        HttpURLConnection c = null;
        try {
            loadAssets(ctx);
            Map<String, String> headers = req.getRequestHeaders();
            String url = req.getUrl().toString();

            int code = -1;
            for (int hops = 0; hops < 5; hops++) {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestMethod("GET");
                c.setConnectTimeout(15000);
                c.setReadTimeout(20000);
                c.setInstanceFollowRedirects(false);
                if (headers != null) {
                    for (Map.Entry<String, String> h : headers.entrySet()) {
                        if (h.getKey() == null) continue;
                        String k = h.getKey().toLowerCase(Locale.US);
                        if (k.equals("accept-encoding") || k.equals("connection")
                                || k.equals("host") || k.equals("content-length")
                                || k.equals("if-none-match") || k.equals("if-modified-since")) continue;
                        c.setRequestProperty(h.getKey(), h.getValue());
                    }
                }
                // uncompressed so the HTML can be edited
                c.setRequestProperty("Accept-Encoding", "identity");

                code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    c.disconnect();
                    c = null;
                    if (loc == null) return null;
                    url = new URL(new URL(url), loc).toString();
                    continue; // follow with the same headers
                }
                break;
            }
            if (c == null || code < 200 || code >= 300) return null;
            String type = c.getContentType();
            if (type == null || !type.toLowerCase(Locale.US).contains("text/html")) return null;
            // only edit text we can actually decode; never serve garbled bytes
            String enc = c.getContentEncoding();
            if (enc != null && !enc.equalsIgnoreCase("identity")) return null;

            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String html = out.toString("UTF-8");
            // Ad fields in the initial config are cleaned by the in-page property
            // trap instead of editing the HTML text, which could rewrite matching
            // strings inside the site's own scripts and break the player.
            String injected = injectIntoHtml(html, snippet(ctx));
            byte[] bytes = injected.getBytes(StandardCharsets.UTF_8);
            WebResourceResponse resp = new WebResourceResponse("text/html", "utf-8",
                    new ByteArrayInputStream(bytes));
            resp.setStatusCodeAndReasonPhrase(code, "OK");
            return resp;
        } catch (Exception e) {
            return null; // fall back to the normal load
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
