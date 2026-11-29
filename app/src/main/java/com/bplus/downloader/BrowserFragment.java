package com.bplus.downloader;

import android.app.AlertDialog;
import android.app.Fragment;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

public class BrowserFragment extends Fragment {

    private WebView web;
    private EditText address;
    private TextView badge;
    private TextView banner;
    private View downloadBtn;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** Media candidates seen on the current page, in discovery order. */
    private final LinkedHashSet<String> mediaCandidates = new LinkedHashSet<>();
    private int blockedCount = 0;
    private String currentHost = "";

    private static final String HOME = "https://www.google.com";

    /** Video/audio URL shapes we can actually save (no DRM, no login bypass). */
    private static final String[] MEDIA_EXT = {
            ".mp4", ".webm", ".mkv", ".mov", ".m4v", ".3gp", ".mp3", ".m4a", ".aac", ".ogg", ".m3u8"
    };

    @Override
    public View onCreateView(LayoutInflater inf, ViewGroup c, Bundle b) {
        View v = inf.inflate(R.layout.fragment_browser, c, false);
        web = v.findViewById(R.id.webView);
        address = v.findViewById(R.id.addressBar);
        badge = v.findViewById(R.id.shieldBadge);
        banner = v.findViewById(R.id.blockedBanner);
        downloadBtn = v.findViewById(R.id.btnDownloadVideo);

        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        web.getSettings().setSupportMultipleWindows(false); // popups can't open windows
        web.getSettings().setBuiltInZoomControls(false);
        web.getSettings().setUserAgentString(DownloadTask.USER_AGENT);

        web.setWebViewClient(new Client());
        web.setWebChromeClient(new WebChromeClient());

        v.findViewById(R.id.btnBack).setOnClickListener(x -> goBack());
        v.findViewById(R.id.btnShield).setOnClickListener(x -> toggleAdBlockForSite());
        downloadBtn.setOnClickListener(x -> showQualitySheet());

        address.setOnEditorActionListener((tv, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || (ev != null && ev.getKeyCode() == 66)) {
                load(address.getText().toString());
                return true;
            }
            return false;
        });

        if (web.getOriginalUrl() == null) load(HOME);
        return v;
    }

    public void load(String input) {
        if (input == null || input.trim().isEmpty()) return;
        input = input.trim();
        String url;
        if (input.startsWith("http://") || input.startsWith("https://")) {
            url = input;
        } else if (input.contains(".") && !input.contains(" ")) {
            url = "https://" + input;
        } else {
            url = "https://www.google.com/search?q=" + Uri.encode(input);
        }
        web.loadUrl(url);
    }

    public boolean canGoBack() { return web != null && web.canGoBack(); }
    public void goBack() { if (web != null && web.canGoBack()) web.goBack(); }

    private void toggleAdBlockForSite() {
        if (currentHost.isEmpty()) return;
        boolean nowOff = !Prefs.adblockDisabledFor(currentHost);
        Prefs.setAdblockDisabledFor(currentHost, nowOff);
        Toast.makeText(getActivity(),
                nowOff ? R.string.adblock_off_site : R.string.adblock_on_site,
                Toast.LENGTH_SHORT).show();
        web.reload();
    }

    private class Client extends WebViewClient {

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            String url = req.getUrl().toString();
            if (isMediaUrl(url)) addCandidate(url);
            if (AdBlocker.isBlocked(url)) {
                blockedCount++;
                updateBadge();
                return AdBlocker.emptyResponse();
            }
            return null;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            String url = req.getUrl().toString();
            if (url.startsWith("intent://") || url.startsWith("tel:")
                    || url.startsWith("mailto:") || url.startsWith("market:")) {
                return true; // don't error out on app links
            }
            // popup control: a navigation with no user gesture to a different
            // host is a redirect/popup; block it when the popup blocker is on
            if (Prefs.popupBlock() && !req.hasGesture() && !req.isRedirect()) {
                String newHost = safeHost(url);
                if (!currentHost.isEmpty() && !newHost.isEmpty() && !newHost.equals(currentHost)) {
                    blockedCount++;
                    updateBadge();
                    return true;
                }
            }
            return false;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            mediaCandidates.clear();
            blockedCount = 0;
            currentHost = safeHost(url);
            ui.post(() -> {
                address.setText(url);
                badge.setVisibility(View.GONE);
                banner.setVisibility(View.GONE);
                downloadBtn.setVisibility(View.GONE);
            });
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            sniffVideos();
            updateBadge();
        }
    }

    private String safeHost(String url) {
        try {
            String h = Uri.parse(url).getHost();
            return h == null ? "" : h.toLowerCase(Locale.US);
        } catch (Exception e) {
            return "";
        }
    }

    static boolean isMediaUrl(String url) {
        String lower = url.toLowerCase(Locale.US);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        for (String ext : MEDIA_EXT) if (lower.endsWith(ext)) return true;
        return false;
    }

    private void addCandidate(String url) {
        boolean added;
        synchronized (mediaCandidates) { added = mediaCandidates.add(url); }
        if (added) ui.post(() -> downloadBtn.setVisibility(View.VISIBLE));
    }

    /** Ask the page for its <video> sources directly (covers players that lazy-load). */
    private void sniffVideos() {
        String js = "(function(){try{var out=[];var vs=document.getElementsByTagName('video');" +
                "for(var i=0;i<vs.length;i++){var v=vs[i];var s=v.currentSrc||v.src||'';" +
                "if(s&&s.indexOf('http')===0)out.push(s);" +
                "var ss=v.getElementsByTagName('source');" +
                "for(var j=0;j<ss.length;j++){var u=ss[j].src;if(u&&u.indexOf('http')===0)out.push(u);}" +
                "}return JSON.stringify(out);}catch(e){return '[]';}})()";
        web.evaluateJavascript(js, result -> {
            if (result == null) return;
            try {
                String r = result;
                if (r.startsWith("\"") && r.endsWith("\"")) r = r.substring(1, r.length() - 1);
                r = r.replace("\\\"", "\"").replace("\\/", "/");
                org.json.JSONArray arr = new org.json.JSONArray(r);
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.getString(i);
                    if (isMediaUrl(s)) addCandidate(s);
                }
            } catch (Exception ignored) {
            }
        });
    }

    private void updateBadge() {
        ui.post(() -> {
            if (blockedCount > 0) {
                badge.setText(String.valueOf(Math.min(blockedCount, 99)));
                badge.setVisibility(View.VISIBLE);
                banner.setText(getString(R.string.ads_blocked_count, blockedCount));
                banner.setVisibility(View.VISIBLE);
                // transient overlay: never cover the page for more than a moment
                ui.removeCallbacks(hideBanner);
                ui.postDelayed(hideBanner, 3000);
            }
        });
    }

    private final Runnable hideBanner = () -> banner.setVisibility(View.GONE);

    // ---------------------------------------------------------- quality sheet

    private static class Option {
        String label;
        String url;
        String kind;   // direct | hls
        long size = -1;
    }

    private void showQualitySheet() {
        List<String> urls;
        synchronized (mediaCandidates) { urls = new ArrayList<>(mediaCandidates); }
        if (urls.isEmpty() || getActivity() == null) return;

        List<Option> options = new ArrayList<>();
        for (String u : urls) {
            Option o = new Option();
            o.url = u;
            if (u.toLowerCase(Locale.US).contains(".m3u8")) {
                o.kind = DownloadStore.KIND_HLS;
                o.label = "HLS";
            } else {
                o.kind = DownloadStore.KIND_DIRECT;
                o.label = Util.guessFilename(u, null);
            }
            options.add(o);
        }

        List<String> labels = new ArrayList<>();
        for (Option o : options) labels.add(rowText(o));

        ArrayAdapter<String> adapter = new ArrayAdapter<>(getActivity(),
                android.R.layout.simple_list_item_1, labels);
        AlertDialog dialog = new AlertDialog.Builder(getActivity())
                .setTitle(R.string.download_video)
                .setAdapter(adapter, (d, which) -> {
                    if (which >= options.size()) return;
                    Option o = options.get(which);
                    DownloadStore.Item it = new DownloadStore.Item();
                    it.id = DownloadService.newId();
                    it.url = o.url;
                    it.kind = o.kind;
                    it.name = o.kind.equals(DownloadStore.KIND_HLS)
                            ? Util.ensureExt("video-" + it.id, ".ts")
                            : Util.guessFilename(o.url, null);
                    it.total = o.size;
                    it.createdAt = System.currentTimeMillis();
                    DownloadService.enqueue(getActivity(), it);
                    Toast.makeText(getActivity(), R.string.download, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.show();

        // resolve real sizes and HLS quality variants in the background;
        // unknown sizes stay marked unknown (never guessed)
        new Thread(() -> {
            List<Option> resolved = new ArrayList<>(options);
            for (int i = 0; i < options.size(); i++) {
                Option o = options.get(i);
                try {
                    if (DownloadStore.KIND_HLS.equals(o.kind)) {
                        M3U8.Playlist pl = M3U8.fetch(o.url);
                        if (pl.encrypted) {
                            o.label = o.label + " (protected)";
                        } else if (pl.isMaster && !pl.variants.isEmpty()) {
                            int at = resolved.indexOf(o);
                            resolved.remove(o);
                            for (M3U8.Variant v : pl.variants) {
                                Option vo = new Option();
                                vo.kind = DownloadStore.KIND_HLS;
                                vo.url = v.url;
                                vo.label = M3U8.shortLabel(v.label);
                                resolved.add(at, vo);
                                at++;
                            }
                        } else if (pl.live) {
                            o.label = o.label + " (live)";
                        }
                    } else {
                        java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                                new java.net.URL(o.url).openConnection();
                        c.setRequestMethod("HEAD");
                        c.setConnectTimeout(8000);
                        c.setReadTimeout(8000);
                        c.setRequestProperty("User-Agent", DownloadTask.USER_AGENT);
                        long len = c.getContentLengthLong();
                        c.disconnect();
                        if (len > 0) o.size = len;
                    }
                } catch (Exception ignored) {
                }
            }
            ui.post(() -> {
                if (!dialog.isShowing()) return;
                options.clear();
                options.addAll(resolved);
                labels.clear();
                for (Option o : options) labels.add(rowText(o));
                adapter.notifyDataSetChanged();
            });
        }, "quality-probe").start();
    }

    private String rowText(Option o) {
        return o.label + "\n" + (o.size > 0 ? Util.formatBytes(o.size) : getString(R.string.size_unknown));
    }
}
