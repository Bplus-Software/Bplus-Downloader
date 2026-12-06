package com.bplus.downloader;

import android.app.AlertDialog;
import android.app.Fragment;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.PictureDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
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
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

public class BrowserFragment extends Fragment {

    /** One browser tab: its own WebView and per-page state. */
    private static class Tab {
        WebView web;
        String pendingUrl;      // restored tab not loaded yet
        final LinkedHashSet<String> media = new LinkedHashSet<>();
        int blockedCount = 0;
        boolean bannerShown = false;
        String host = "";
    }

    private final List<Tab> tabs = new ArrayList<>();
    private int active = -1;

    private androidx.swiperefreshlayout.widget.SwipeRefreshLayout swipe;
    private FrameLayout webContainer;
    private FrameLayout tabsOverlay;
    private EditText address;
    private TextView badge;
    private TextView tabBadge;
    private TextView banner;
    private View downloadBtn;
    private LinearLayout quickSites;
    private ImageButton starBtn;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private static final String GOOGLE = "https://www.google.com";

    /** Home page address; about:blank when the user chose a blank page. */
    private String homeTarget() {
        String mode = Prefs.homeMode();
        if ("blank".equals(mode)) return "about:blank";
        if ("custom".equals(mode)) {
            String u = Prefs.normalizeHome(Prefs.homeUrl());
            if (u != null) return u;
        }
        return GOOGLE;
    }

    private String newTabUrl() {
        return Prefs.newTabHome() ? homeTarget() : "about:blank";
    }

    private void goHome() {
        Tab t = tab();
        if (t == null || t.web == null) { openTab(homeTarget()); return; }
        t.web.loadUrl(homeTarget());
    }

    private void homeMenu() {
        if (getActivity() == null) return;
        String[] items = {getString(R.string.home_set_current), getString(R.string.home_open_settings)};
        new AlertDialog.Builder(getActivity())
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        WebView w = web();
                        String u = w == null ? null : w.getUrl();
                        String n = Prefs.normalizeHome(u);
                        if (n == null || u.startsWith("about:")) {
                            Toast.makeText(getActivity(), R.string.home_bad_address, Toast.LENGTH_SHORT).show();
                        } else {
                            Prefs.homeUrl(n);
                            Prefs.homeMode("custom");
                            Toast.makeText(getActivity(), R.string.home_saved, Toast.LENGTH_SHORT).show();
                        }
                    } else {
                        ((MainActivity) getActivity()).openOverlay(new SettingsActivity());
                    }
                })
                .show();
    }

    private static final String[] MEDIA_EXT = {
            ".mp4", ".webm", ".mkv", ".mov", ".m4v", ".3gp", ".mp3", ".m4a", ".aac", ".ogg", ".m3u8", ".mpd"
    };

    @Override
    public View onCreateView(LayoutInflater inf, ViewGroup c, Bundle b) {
        View v = inf.inflate(R.layout.fragment_browser, c, false);
        webContainer = v.findViewById(R.id.webContainer);
        swipe = v.findViewById(R.id.swipeRefresh);
        swipe.setColorSchemeColors(0xFF3F8CFF);
        swipe.setProgressBackgroundColorSchemeColor(0xFF1A2138);
        // refresh only when the active tab's page is scrolled to the very top
        swipe.setOnChildScrollUpCallback((parent, child) -> {
            WebView w = web();
            return w == null || w.getScrollY() > 0;
        });
        swipe.setOnRefreshListener(() -> {
            WebView w = web();
            if (w != null) w.reload();
            else swipe.setRefreshing(false);
            ui.postDelayed(() -> swipe.setRefreshing(false), 8000); // safety stop
        });
        tabsOverlay = v.findViewById(R.id.tabsOverlay);
        address = v.findViewById(R.id.addressBar);
        badge = v.findViewById(R.id.shieldBadge);
        tabBadge = v.findViewById(R.id.tabBadge);
        banner = v.findViewById(R.id.blockedBanner);
        downloadBtn = v.findViewById(R.id.btnDownloadVideo);
        quickSites = v.findViewById(R.id.quickSites);
        buildQuickSites();
        starBtn = v.findViewById(R.id.btnStar);

        v.findViewById(R.id.btnBack).setOnClickListener(x -> goBack());
        View homeBtn = v.findViewById(R.id.btnHome);
        homeBtn.setOnClickListener(x -> goHome());
        homeBtn.setOnLongClickListener(x -> { homeMenu(); return true; });
        v.findViewById(R.id.btnShield).setOnClickListener(x -> toggleAdBlockForSite());
        v.findViewById(R.id.btnTabs).setOnClickListener(x -> showTabsOverlay());
        starBtn.setOnClickListener(x -> toggleBookmark());
        downloadBtn.setOnClickListener(x -> showQualitySheet());

        address.setOnEditorActionListener((tv, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || (ev != null && ev.getKeyCode() == 66)) {
                load(address.getText().toString());
                return true;
            }
            return false;
        });

        if (tabs.isEmpty()) restoreOrOpenHome();
        return v;
    }

    // ---------------------------------------------------------- session restore

    private void restoreOrOpenHome() {
        if (Prefs.restoreTabs() && !Prefs.startHome()) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray(Prefs.sessionTabs());
                int act = Prefs.sessionActive();
                if (arr.length() > 0) {
                    int want = Math.max(0, Math.min(act, arr.length() - 1));
                    for (int i = 0; i < arr.length(); i++) {
                        String url = arr.optString(i, "");
                        if (url.isEmpty()) continue;
                        // only the saved-active tab loads now; the rest load on first switch
                        openTabLazy(url, i == want);
                    }
                    if (!tabs.isEmpty()) {
                        switchTab(Math.min(want, tabs.size() - 1));
                        return;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        openTab(Prefs.startHome() ? homeTarget() : newTabUrl());
    }

    private void openTabLazy(String url, boolean loadNow) {
        openTab(loadNow ? url : null);
        Tab t = tab();
        if (t != null && !loadNow) t.pendingUrl = url;
    }

    private void saveSession() {
        if (!Prefs.restoreTabs() || tabs.isEmpty()) return;
        org.json.JSONArray arr = new org.json.JSONArray();
        for (Tab t : tabs) {
            String u = t.pendingUrl != null ? t.pendingUrl : t.web.getUrl();
            arr.put(u == null ? "" : u);
        }
        Prefs.sessionTabs(arr.toString());
        Prefs.sessionActive(Math.max(0, Math.min(active, tabs.size() - 1)));
    }

    @Override
    public void onPause() {
        saveSession();
        super.onPause();
    }

    // ---------------------------------------------------------- tabs

    private Tab tab() { return active >= 0 && active < tabs.size() ? tabs.get(active) : null; }
    private WebView web() { Tab t = tab(); return t == null ? null : t.web; }

    private void openTab(String url) {
        if (getActivity() == null) return;
        Tab t = new Tab();
        t.web = new WebView(getActivity());
        t.web.getSettings().setJavaScriptEnabled(true);
        t.web.getSettings().setDomStorageEnabled(true);
        t.web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        t.web.getSettings().setSupportMultipleWindows(false);
        t.web.getSettings().setBuiltInZoomControls(false);
        t.web.getSettings().setUserAgentString(DownloadTask.USER_AGENT);
        t.web.setWebViewClient(new Client(t));
        installBlocker(t.web);
        t.web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                if (getActivity() instanceof MainActivity) ((MainActivity) getActivity()).showCustomView(view, cb);
                else cb.onCustomViewHidden();
            }

            @Override
            public void onHideCustomView() {
                if (getActivity() instanceof MainActivity) ((MainActivity) getActivity()).hideCustomView();
            }
        });
        t.web.setDownloadListener((u, ua, cd, mime, len) -> ui.post(() -> {
            if (getActivity() == null || u == null) return;
            String lu = u.toLowerCase(Locale.US);
            if (!lu.startsWith("http://") && !lu.startsWith("https://")) {
                Toast.makeText(getActivity(), R.string.file_not_supported, Toast.LENGTH_SHORT).show();
                return;
            }
            Option o = new Option();
            o.url = u;
            o.kind = DownloadStore.KIND_DIRECT;
            o.name = Util.guessFilename(u, cd);
            o.label = o.name;
            o.size = len > 0 ? len : -1;
            List<Option> one = new ArrayList<>();
            one.add(o);
            openDownloadDialog(one);
        }));
        tabs.add(t);
        switchTab(tabs.size() - 1);
        if (url != null) t.web.loadUrl(url);
    }

    /** Native bridge read by the page scripts: pause state, selectors and YouTube rules. */
    private static class Bridge {
        @android.webkit.JavascriptInterface
        public boolean on(String host) {
            String h = host == null ? "" : host.toLowerCase(Locale.US);
            return Prefs.adBlock() && !Prefs.adblockDisabledFor(h);
        }

        @android.webkit.JavascriptInterface
        public boolean ytOn(String host) { return on(host) && Prefs.ytBlock(); }

        @android.webkit.JavascriptInterface
        public String cosmetic(String host) {
            try {
                java.util.List<String> sels = new java.util.ArrayList<>(FilterEngine.selectorsFrom(host, true,
                        Prefs.shieldTrackers(), Prefs.shieldCookies(), Prefs.shieldAnnoy()));
                if (Prefs.listAr()) sels.addAll(FilterEngine.selectorsArabic(host));
                return new org.json.JSONArray(sels).toString();
            } catch (Exception e) {
                return "[]";
            }
        }

        @android.webkit.JavascriptInterface
        public String yt() {
            try {
                RulesStore.Yt y = RulesStore.yt();
                if (y == null) return "{}";
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("version", y.version);
                o.put("fields", new org.json.JSONArray(y.fields));
                o.put("selectors", new org.json.JSONArray(y.selectors));
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }
    }

    /** Scripts that run before the page's own scripts when the WebView supports it. */
    private void installBlocker(WebView web) {
        try {
            web.addJavascriptInterface(new Bridge(), "__bplusCfg");
            if (androidx.webkit.WebViewFeature.isFeatureSupported(
                    androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                java.util.Set<String> all = new java.util.HashSet<>();
                all.add("*");
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web,
                        YtAdBlock.cosmeticScript(getActivity()), all);
                java.util.Set<String> yt = new java.util.HashSet<>();
                yt.add("https://m.youtube.com");
                yt.add("https://www.youtube.com");
                yt.add("https://youtube.com");
                yt.add("https://music.youtube.com");
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web,
                        "window.__bplusDocStart=true;" + YtAdBlock.script(getActivity()), yt);
            }
        } catch (Throwable ignored) {
            // fall back to the late injection below
        }
    }

    private void switchTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        WebView current = web();
        if (current != null) webContainer.removeView(current);
        active = index;
        Tab t = tab();
        webContainer.addView(t.web, new FrameLayout.LayoutParams(-1, -1));
        tabsOverlay.setVisibility(View.GONE);
        if (t.pendingUrl != null && t.web.getUrl() == null) {
            String u = t.pendingUrl;
            t.pendingUrl = null;
            t.web.loadUrl(u);
        }
        refreshChrome();
        saveSession();
    }

    private void closeTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        Tab t = tabs.remove(index);
        if (t.web.getParent() != null) webContainer.removeView(t.web);
        t.web.destroy();
        if (tabs.isEmpty()) {
            active = -1;
            openTab(newTabUrl());
            return;
        }
        if (active >= tabs.size()) active = tabs.size() - 1;
        else if (index < active) active--;
        if (tabsOverlay.getVisibility() == View.VISIBLE) {
            buildTabsGrid();
        } else {
            switchTab(active);
        }
        saveSession();
    }

    /** Chrome-style back: overlay closes, then in-tab history, else not handled. */
    public boolean handleBack() {
        if (tabsOverlay.getVisibility() == View.VISIBLE) {
            tabsOverlay.setVisibility(View.GONE);
            return true;
        }
        WebView w = web();
        if (w != null && w.canGoBack()) {
            w.goBack();
            return true;
        }
        return false;
    }

    public boolean canGoBack() { WebView w = web(); return w != null && w.canGoBack(); }
    public void goBack() { WebView w = web(); if (w != null && w.canGoBack()) w.goBack(); }

    private static final String[][] QUICK = {
            {"Google", "https://www.google.com"}, {"Wikipedia", "https://www.wikipedia.org"},
            {"GitHub", "https://github.com"}, {"Archive", "https://archive.org"}};

    private void buildQuickSites() {
        quickSites.removeAllViews();
        TextView title = new TextView(getActivity());
        title.setText(R.string.quick_sites);
        title.setTextColor(0xFFF0F2F5);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(4), dp(8), dp(4), dp(14));
        quickSites.addView(title);
        LinearLayout row = new LinearLayout(getActivity());
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (String[] q : QUICK) {
            LinearLayout cell = new LinearLayout(getActivity());
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView tile = new TextView(getActivity());
            tile.setText(q[0].substring(0, 1));
            tile.setTextColor(0xFF3F8CFF);
            tile.setTextSize(22);
            tile.setTypeface(Typeface.DEFAULT_BOLD);
            tile.setGravity(Gravity.CENTER);
            tile.setBackgroundResource(R.drawable.bg_card_round);
            cell.addView(tile, new LinearLayout.LayoutParams(dp(64), dp(64)));
            TextView nm = new TextView(getActivity());
            nm.setText(q[0]);
            nm.setTextColor(0xFF98A2B8);
            nm.setTextSize(12);
            nm.setPadding(0, dp(6), 0, 0);
            nm.setGravity(Gravity.CENTER);
            cell.addView(nm);
            final String url = q[1];
            cell.setOnClickListener(x -> { Tab t = tab(); if (t != null) t.web.loadUrl(url); });
            row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        quickSites.addView(row);
    }

    /** The quick-sites page shows only while the active tab is blank. */
    private void updateQuick() {
        if (quickSites == null) return;
        Tab t = tab();
        String u = t == null ? null : t.web.getUrl();
        boolean blank = t != null && t.pendingUrl == null && (u == null || u.isEmpty() || u.startsWith("about:blank"));
        quickSites.setVisibility(blank ? View.VISIBLE : View.GONE);
    }

    private void refreshChrome() {
        Tab t = tab();
        if (t == null) return;
        updateQuick();
        tabBadge.setText(String.valueOf(Math.min(tabs.size(), 99)));
        address.setText(t.web.getUrl() == null ? "" : t.web.getUrl());
        badge.setVisibility(t.blockedCount > 0 ? View.VISIBLE : View.GONE);
        badge.setText(String.valueOf(Math.min(t.blockedCount, 99)));
        banner.setVisibility(View.GONE);
        downloadBtn.setVisibility(t.media.isEmpty() ? View.GONE : View.VISIBLE);
        refreshStar();
    }

    private void refreshStar() {
        WebView w = web();
        boolean marked = w != null && w.getUrl() != null
                && DownloadStore.get(getActivity()).isBookmarked(w.getUrl());
        starBtn.setImageResource(marked ? R.drawable.ic_star_fill : R.drawable.ic_star);
    }

    // ---------------------------------------------------------- tab switcher

    private void showTabsOverlay() {
        buildTabsGrid();
        tabsOverlay.setVisibility(View.VISIBLE);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildTabsGrid() {
        if (getActivity() == null) return;
        tabsOverlay.removeAllViews();

        LinearLayout root = new LinearLayout(getActivity());
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0F1424);

        // header: history button, title, new tab button
        LinearLayout header = new LinearLayout(getActivity());
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(8), dp(8), dp(8));

        ImageButton historyBtn = new ImageButton(getActivity());
        historyBtn.setImageResource(R.drawable.ic_clock);
        historyBtn.setBackgroundColor(0x00000000);
        historyBtn.setOnClickListener(x ->
                ((MainActivity) getActivity()).openOverlay(new HistoryActivity()));
        header.addView(historyBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));

        TextView title = new TextView(getActivity());
        title.setText(R.string.tabs_title);
        title.setTextColor(0xFFF0F2F5);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        ImageButton closeOverlay = new ImageButton(getActivity());
        closeOverlay.setImageResource(R.drawable.ic_close);
        closeOverlay.setBackgroundColor(0x00000000);
        closeOverlay.setOnClickListener(x -> tabsOverlay.setVisibility(View.GONE));
        header.addView(closeOverlay, new LinearLayout.LayoutParams(dp(40), dp(40)));
        root.addView(header);

        ScrollView scroll = new ScrollView(getActivity());
        LinearLayout grid = new LinearLayout(getActivity());
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(12), dp(4), dp(12), dp(24));
        scroll.addView(grid);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        int cardW = (getResources().getDisplayMetrics().widthPixels - dp(12 * 2 + 12)) / 2;
        int cardH = (int) (cardW * 1.15);

        List<View> cards = new ArrayList<>();
        for (int i = 0; i < tabs.size(); i++) cards.add(tabCard(i, cardW, cardH));
        cards.add(newTabCard(cardW, cardH));

        for (int i = 0; i < cards.size(); i += 2) {
            LinearLayout row = new LinearLayout(getActivity());
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            rowLp.setMargins(0, 0, 0, dp(12));
            row.setLayoutParams(rowLp);
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(cardW, cardH);
            if (i + 1 < cards.size()) cardLp.setMargins(0, 0, dp(12), 0);
            row.addView(cards.get(i), cardLp);
            if (i + 1 < cards.size()) {
                row.addView(cards.get(i + 1), new LinearLayout.LayoutParams(cardW, cardH));
            }
            grid.addView(row);
        }

        tabsOverlay.addView(root, new FrameLayout.LayoutParams(-1, -1));
    }

    private View tabCard(int index, int w, int h) {
        Tab t = tabs.get(index);
        LinearLayout card = new LinearLayout(getActivity());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card_round);
        if (index == active) card.setBackgroundColor(0xFF1A2740);

        // title row with close button
        LinearLayout top = new LinearLayout(getActivity());
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(6), dp(8), 0);
        TextView name = new TextView(getActivity());
        String tabTitle = t.web.getTitle();
        name.setText(tabTitle == null || tabTitle.isEmpty()
                ? safeHost(t.web.getUrl()) : tabTitle);
        name.setTextColor(0xFFF0F2F5);
        name.setTextSize(13);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton close = new ImageButton(getActivity());
        close.setImageResource(R.drawable.ic_close);
        close.setBackgroundColor(0x00000000);
        close.setOnClickListener(x -> closeTab(index));
        top.addView(close, new LinearLayout.LayoutParams(dp(32), dp(32)));
        card.addView(top);

        // thumbnail
        ImageView thumb = new ImageView(getActivity());
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        try {
            android.graphics.Picture pic = t.web.capturePicture();
            if (pic != null && pic.getWidth() > 0) {
                thumb.setImageDrawable(new PictureDrawable(pic));
            }
        } catch (Exception ignored) {
        }
        LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(-1, 0, 1);
        thumbLp.setMargins(dp(8), dp(6), dp(8), dp(4));
        card.addView(thumb, thumbLp);

        TextView url = new TextView(getActivity());
        url.setText(safeHost(t.web.getUrl()));
        url.setTextColor(0xFF98A2B8);
        url.setTextSize(11);
        url.setSingleLine(true);
        url.setGravity(Gravity.CENTER);
        card.addView(url, new LinearLayout.LayoutParams(-1, -2));
        card.setPadding(0, 0, 0, dp(8));

        card.setOnClickListener(x -> switchTab(index));
        return card;
    }

    private View newTabCard(int w, int h) {
        LinearLayout card = new LinearLayout(getActivity());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackgroundResource(R.drawable.bg_card_round);
        TextView plus = new TextView(getActivity());
        plus.setText("+");
        plus.setTextColor(0xFF3F8CFF);
        plus.setTextSize(44);
        plus.setGravity(Gravity.CENTER);
        card.addView(plus);
        TextView label = new TextView(getActivity());
        label.setText(R.string.new_tab);
        label.setTextColor(0xFF3F8CFF);
        label.setTextSize(14);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setGravity(Gravity.CENTER);
        card.addView(label);
        card.setOnClickListener(x -> openTab(newTabUrl()));
        return card;
    }

    // ---------------------------------------------------------- navigation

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
        WebView w = web();
        if (w != null) w.loadUrl(url);
    }

    private void toggleBookmark() {
        WebView w = web();
        if (w == null || w.getUrl() == null || !w.getUrl().startsWith("http")) return;
        DownloadStore store = DownloadStore.get(getActivity());
        String url = w.getUrl();
        if (store.isBookmarked(url)) {
            store.removeBookmark(url);
            Toast.makeText(getActivity(), R.string.bookmark_removed, Toast.LENGTH_SHORT).show();
        } else {
            String title = w.getTitle();
            store.addBookmark(url, title == null || title.isEmpty() ? safeHost(url) : title);
            Toast.makeText(getActivity(), R.string.bookmark_added, Toast.LENGTH_SHORT).show();
        }
        refreshStar();
    }

    private void toggleAdBlockForSite() {
        final Tab t = tab();
        if (t == null || t.host.isEmpty() || getActivity() == null) return;
        if (YtAdBlock.isYouTubeHost(t.host)) {
            t.web.evaluateJavascript("JSON.stringify(window.__bplusDiag||null)",
                    r -> showSiteDialog(t, r));
        } else {
            showSiteDialog(t, null);
        }
    }

    /** One status line: when the lists were last downloaded and how many rules are active. */
    private String rulesLine() {
        long when = Prefs.rulesUpdated();
        int total = FilterEngine.totalRules();
        String date = when == 0 ? getString(R.string.rules_never)
                : java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                java.text.DateFormat.SHORT).format(new java.util.Date(when));
        return "\u200b" + getString(R.string.rules_line, date,
                total);
    }

    private void showSiteDialog(final Tab t, String ytDiagJson) {
        if (getActivity() == null) return;
        final boolean paused = Prefs.adblockDisabledFor(t.host);
        StringBuilder msg = new StringBuilder(getString(
                paused ? R.string.site_paused_state : R.string.site_active_state,
                t.host, t.blockedCount));
        msg.append("\n\n").append(getString(R.string.diag_cookies,
                getString(paused ? R.string.diag_on : R.string.diag_off)));
        if (YtAdBlock.isYouTubeHost(t.host)) {
            String line = getString(R.string.diag_yt_none);
            try {
                String r = ytDiagJson == null ? "null" : ytDiagJson;
                if (r.startsWith("\"") && r.endsWith("\"")) {
                    r = r.substring(1, r.length() - 1).replace("\\\"", "\"");
                }
                if (!r.equals("null")) {
                    org.json.JSONObject o = new org.json.JSONObject(r);
                    line = getString(R.string.diag_yt,
                            o.optString("trap", "?"), o.optInt("stripped", 0) + o.optInt("fetchStripped", 0))
                            + " " + getString(R.string.diag_yt2, o.optBoolean("docStart") ? "yes" : "no",
                            o.optInt("rules", 0));
                }
            } catch (Exception ignored) {
            }
            msg.append("\n").append(line);
        }
        msg.append("\n").append(rulesLine());
        final android.widget.LinearLayout box = new android.widget.LinearLayout(getActivity());
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        final int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        final TextView info = new TextView(getActivity());
        info.setText(msg.toString());
        info.setTextSize(14);
        info.setTextColor(0xFFF0F2F5);
        box.addView(info);
        final TextView rulesBtn = new TextView(getActivity());
        rulesBtn.setText(R.string.rules_update_now);
        rulesBtn.setTextColor(0xFF3F8CFF);
        rulesBtn.setTextSize(14);
        rulesBtn.setTypeface(Typeface.DEFAULT_BOLD);
        rulesBtn.setPadding(0, pad / 2, 0, pad / 2);
        rulesBtn.setOnClickListener(x -> {
            rulesBtn.setText(R.string.rules_updating);
            rulesBtn.setEnabled(false);
            RulesStore.updateAsync(getActivity(), ok -> ui.post(() -> {
                if (getActivity() == null) return;
                rulesBtn.setText(R.string.rules_update_now);
                rulesBtn.setEnabled(true);
                info.setText(info.getText().toString().replaceAll("(?s)\n[^\n]*\u200b[^\n]*$", "")
                        + "\n" + rulesLine());
                Toast.makeText(getActivity(), ok ? R.string.rules_updated_ok : R.string.rules_updated_fail,
                        Toast.LENGTH_SHORT).show();
            }));
        });
        box.addView(rulesBtn);
        new AlertDialog.Builder(getActivity())
                .setTitle(t.host)
                .setView(box)
                .setPositiveButton(paused ? R.string.resume_blocking : R.string.pause_blocking,
                        (d, w) -> {
                            Prefs.setAdblockDisabledFor(t.host, !paused);
                            Toast.makeText(getActivity(),
                                    paused ? R.string.adblock_on_site : R.string.adblock_off_site,
                                    Toast.LENGTH_SHORT).show();
                            t.web.reload();
                        })
                .setNeutralButton(R.string.clear_site_data, (d, w) ->
                        new AlertDialog.Builder(getActivity())
                                .setTitle(R.string.clear_site_data)
                                .setMessage(getString(R.string.clear_site_warning, t.host))
                                .setPositiveButton(R.string.clear_site_data, (d2, w2) -> {
                                    clearSiteState(t);
                                    Toast.makeText(getActivity(), R.string.site_data_cleared,
                                            Toast.LENGTH_SHORT).show();
                                    t.web.reload();
                                })
                                .setNegativeButton(R.string.cancel, null)
                                .show())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /**
     * Explicit user action only (never part of pause/resume): clears this site's
     * cookies, local/session storage and the cache. Signs the user out of the site.
     */
    private void clearSiteState(Tab t) {
        try {
            String host = t.host;
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            String[] bases = {"https://" + host + "/", "http://" + host + "/"};
            for (String base : bases) {
                String all = cm.getCookie(base);
                if (all == null) continue;
                for (String pair : all.split(";")) {
                    String name = pair.trim();
                    int eq = name.indexOf('=');
                    if (eq > 0) name = name.substring(0, eq);
                    if (name.isEmpty()) continue;
                    String dead = name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/";
                    cm.setCookie(base, dead);
                    cm.setCookie(base, dead + "; Domain=" + host);
                    cm.setCookie(base, dead + "; Domain=." + host);
                }
            }
            cm.flush();
            t.web.evaluateJavascript("try{localStorage.clear();sessionStorage.clear();}catch(e){}", null);
            t.web.clearCache(true);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------- web client

    private class Client extends WebViewClient {
        private final Tab tab;

        Client(Tab tab) { this.tab = tab; }

        private boolean isActive() { return tab() == this.tab; }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            String url = req.getUrl().toString();
            if (isMediaUrl(url)) addCandidate(tab, url);
            // like uBlock's "suspend network until lists are loaded": the first requests
            // wait (on this network thread, never the UI) so the first page is filtered too
            if (!RulesStore.isReady() && Prefs.adBlock()) RulesStore.awaitReady(2500);
            // YouTube blocking is cosmetic-only (fail-safe): no main-frame HTML
            // interception or response rewriting, so playback paths are untouched.
            // paused site: nothing is intercepted for this page, including
            // third-party requests the page makes (its own detection probes)
            if (!Prefs.adblockDisabledFor(tab.host) && AdBlocker.isBlocked(url)) {
                tab.blockedCount++;
                updateBadge(tab);
                return AdBlocker.emptyResponse();
            }
            // filter-list rules (EasyList-style); never for the page itself
            if (Prefs.adBlock() && !req.isForMainFrame() && !Prefs.adblockDisabledFor(tab.host)) {
                java.util.Map<String, String> hd = req.getRequestHeaders();
                int type = FilterEngine.typeOf(url, hd == null ? null : hd.get("Accept"),
                        hd == null ? null : hd.get("X-Requested-With"),
                        hd == null ? null : hd.get("Sec-Fetch-Dest"), false);
                if (FilterEngine.blockedBy(url, tab.host, type, true, Prefs.shieldTrackers(),
                        Prefs.shieldCookies(), Prefs.shieldAnnoy())
                        || (Prefs.listAr() && FilterEngine.blockedByArabic(url, tab.host, type))) {
                    tab.blockedCount++;
                    updateBadge(tab);
                    return AdBlocker.standIn(type);
                }
            }
            return null;
        }

        @android.annotation.TargetApi(26)
        @Override
        public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
            // the page's renderer died: without this the whole app is killed
            final String url = view.getUrl();
            ui.post(() -> {
                int i = tabs.indexOf(tab);
                if (i < 0) return;
                boolean only = tabs.size() == 1;
                closeTab(i);
                if (only && url != null && tab() != null) tab().web.loadUrl(url);
                if (getActivity() != null)
                    Toast.makeText(getActivity(), R.string.tab_crashed, Toast.LENGTH_LONG).show();
            });
            return true;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            String url = req.getUrl().toString();
            if (url.startsWith("intent://") || url.startsWith("tel:")
                    || url.startsWith("mailto:") || url.startsWith("market:")) {
                return true;
            }
            if (Prefs.popupBlock() && Prefs.adBlock() && !Prefs.adblockDisabledFor(tab.host)
                    && !tab.host.isEmpty() && !safeHost(url).equals(tab.host)
                    && FilterEngine.popupBlockedBy(url, tab.host, Prefs.listAr())) {
                // a $popup rule from the filter lists names this address
                tab.blockedCount++;
                updateBadge(tab);
                return true;
            }
            if (Prefs.popupBlock() && !Prefs.adblockDisabledFor(tab.host)
                    && !req.hasGesture() && !req.isRedirect()) {
                String newHost = safeHost(url);
                if (!tab.host.isEmpty() && !newHost.isEmpty() && !newHost.equals(tab.host)) {
                    tab.blockedCount++;
                    updateBadge(tab);
                    return true;
                }
            }
            return false;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            ui.post(BrowserFragment.this::updateQuick);
            tab.media.clear();
            tab.blockedCount = 0;
            tab.bannerShown = false;
            tab.host = safeHost(url);
            tab.pendingUrl = null;
            saveSession();
            try {
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(
                        view, Prefs.adblockDisabledFor(tab.host));
            } catch (Exception ignored) {
            }
            injectYt(view);
            if (isActive()) {
                ui.post(() -> {
                    address.setText(url);
                    badge.setVisibility(View.GONE);
                    banner.setVisibility(View.GONE);
                    downloadBtn.setVisibility(View.GONE);
                    refreshStar();
                });
            }
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            injectYt(view);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            ui.post(BrowserFragment.this::updateQuick);
            ui.post(() -> swipe.setRefreshing(false));
            // record history
            if (Prefs.saveHistory() && url != null && url.startsWith("http")
                    && getActivity() != null) {
                String title = view.getTitle();
                DownloadStore.get(getActivity()).addVisit(url,
                        title == null || title.isEmpty() ? safeHost(url) : title);
            }
            // YouTube SPA navigations don't re-run the injected script; re-apply it
            if (Prefs.adBlock() && Prefs.ytBlock() && YtAdBlock.isYouTubeHost(tab.host)
                    && !Prefs.adblockDisabledFor(tab.host)) {
                view.evaluateJavascript(YtAdBlock.script(view.getContext()), null);
            }
            sniffVideos(tab);
            if (isActive()) {
                updateBadge(tab);
                ui.post(() -> refreshStar());
            }
        }
    }

    /** Idempotent: the script guards itself with a window flag. Runs as early as WebView allows. */
    private void injectYt(WebView view) {
        try {
            String u = view.getUrl();
            String h = u == null ? "" : safeHost(u);
            if (Prefs.adBlock() && Prefs.ytBlock() && YtAdBlock.isYouTubeHost(h)
                    && !Prefs.adblockDisabledFor(h)) {
                view.evaluateJavascript(YtAdBlock.script(view.getContext()), null);
            }
        } catch (Exception ignored) {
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
        String path = q >= 0 ? lower.substring(0, q) : lower;
        for (String ext : MEDIA_EXT) if (path.endsWith(ext)) return true;
        return manifestKind(url) != null;
    }

    /** "hls" or "dash" for a manifest URL, including ones whose path does not end in the extension. */
    static String manifestKind(String url) {
        if (url == null) return null;
        String lower = url.toLowerCase(Locale.US);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        String query = q >= 0 ? lower.substring(q + 1) : "";
        if (path.endsWith(".m3u8")) return DownloadStore.KIND_HLS;
        if (path.endsWith(".mpd")) return DownloadStore.KIND_DASH;
        if (path.contains(".m3u8/") || path.contains("/m3u8/")
                || query.contains("format=m3u8") || query.contains("type=m3u8")
                || query.contains("fmt=m3u8") || query.contains("=.m3u8")) return DownloadStore.KIND_HLS;
        if (path.contains(".mpd/") || query.contains("format=mpd") || query.contains("type=mpd")
                || query.contains("format=dash") || query.contains("type=dash")) return DownloadStore.KIND_DASH;
        return null;
    }

    private void addCandidate(Tab tab, String url) {
        boolean added;
        synchronized (tab.media) { added = tab.media.add(url); }
        if (added && tab() == tab) ui.post(() -> downloadBtn.setVisibility(View.VISIBLE));
    }

    private void sniffVideos(Tab tab) {
        String js = "(function(){try{var out=[];var vs=document.getElementsByTagName('video');" +
                "for(var i=0;i<vs.length;i++){var v=vs[i];var s=v.currentSrc||v.src||'';" +
                "if(s&&s.indexOf('http')===0)out.push(s);" +
                "var ss=v.getElementsByTagName('source');" +
                "for(var j=0;j<ss.length;j++){var u=ss[j].src;if(u&&u.indexOf('http')===0)out.push(u);}" +
                "}return JSON.stringify(out);}catch(e){return '[]';}})()";
        tab.web.evaluateJavascript(js, result -> {
            if (result == null) return;
            try {
                String r = result;
                if (r.startsWith("\"") && r.endsWith("\"")) r = r.substring(1, r.length() - 1);
                r = r.replace("\\\"", "\"").replace("\\/", "/");
                org.json.JSONArray arr = new org.json.JSONArray(r);
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.getString(i);
                    if (isMediaUrl(s)) addCandidate(tab, s);
                }
            } catch (Exception ignored) {
            }
        });
    }

    /** Badge updates live; the pill shows once per page and never comes back. */
    private void updateBadge(Tab tab) {
        ui.post(() -> {
            if (tab != tab()) return;
            if (tab.blockedCount > 0) {
                badge.setText(String.valueOf(Math.min(tab.blockedCount, 99)));
                badge.setVisibility(View.VISIBLE);
                if (!tab.bannerShown) {
                    tab.bannerShown = true;
                    banner.setText(getString(R.string.ads_blocked_count, tab.blockedCount));
                    banner.setVisibility(View.VISIBLE);
                    ui.postDelayed(() -> banner.setVisibility(View.GONE), 3000);
                }
            }
        });
    }

    // ---------------------------------------------------------- quality sheet

    private static class Option {
        String label;
        String name;
        String url;
        String kind;   // direct | hls
        long size = -1;
        String note;   // e.g. video only
    }

    private void showQualitySheet() {
        Tab t = tab();
        if (t == null) return;
        List<String> urls;
        synchronized (t.media) { urls = new ArrayList<>(t.media); }
        if (urls.isEmpty() || getActivity() == null) return;

        List<Option> options = new ArrayList<>();
        for (String u : urls) {
            Option o = new Option();
            o.url = u;
            String mk = manifestKind(u);
            if (DownloadStore.KIND_HLS.equals(mk)) {
                o.kind = DownloadStore.KIND_HLS;
                o.label = "HLS";
            } else if (DownloadStore.KIND_DASH.equals(mk)) {
                o.kind = DownloadStore.KIND_DASH;
                o.label = "DASH";
            } else {
                o.kind = DownloadStore.KIND_DIRECT;
                o.label = Util.guessFilename(u, null);
                o.name = o.label;
            }
            options.add(o);
        }
        openDownloadDialog(options);
    }

    private void openDownloadDialog(List<Option> options) {

        boolean allAudio = true, allVideo = true;
        for (Option o : options) {
            int ty = (DownloadStore.KIND_HLS.equals(o.kind) || DownloadStore.KIND_DASH.equals(o.kind)) ? Util.T_VIDEO : Util.typeOf(o.name);
            if (ty != Util.T_AUDIO) allAudio = false;
            if (ty != Util.T_VIDEO) allVideo = false;
        }
        int titleRes = allAudio ? R.string.download_audio
                : allVideo ? R.string.download_video : R.string.download_file;

        final int[] sel = {0};
        android.app.Activity act = getActivity();
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(16));
        android.graphics.drawable.GradientDrawable bgd = new android.graphics.drawable.GradientDrawable();
        bgd.setColor(getResources().getColor(R.color.card));
        bgd.setCornerRadius(dp(26));
        bgd.setStroke(dp(1), getResources().getColor(R.color.border));
        root.setBackground(bgd);

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView icon = new TextView(act);
        icon.setText(allAudio ? "\u266A" : allVideo ? "\u25B6" : "\u2193");
        icon.setTextColor(getResources().getColor(R.color.accent));
        icon.setTextSize(20);
        icon.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable ibg = new android.graphics.drawable.GradientDrawable();
        ibg.setColor(getResources().getColor(R.color.card2));
        ibg.setCornerRadius(dp(12));
        icon.setBackground(ibg);
        head.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout titles = new LinearLayout(act);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(12), 0);
        TextView title = new TextView(act);
        boolean multi = options.size() > 1;
        title.setText(multi ? R.string.pick_quality : titleRes);
        title.setTextColor(getResources().getColor(R.color.text));
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        TextView subT = new TextView(act);
        WebView pw = web();
        String pageTitle = pw == null ? null : pw.getTitle();
        if (pageTitle != null && !pageTitle.trim().isEmpty()) subT.setText(pageTitle);
        else subT.setText(allAudio ? R.string.type_audio : allVideo ? R.string.type_video : R.string.type_file);
        subT.setSingleLine(true);
        subT.setEllipsize(android.text.TextUtils.TruncateAt.END);
        subT.setTextColor(getResources().getColor(R.color.sub));
        subT.setTextSize(13);
        titles.addView(title);
        titles.addView(subT);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(head);

        View div = new View(act);
        div.setBackgroundColor(getResources().getColor(R.color.border));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.setMargins(0, dp(14), 0, dp(10));
        root.addView(div, dlp);

        LinearLayout rows = new LinearLayout(act);
        rows.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = new ScrollView(act);
        sv.addView(rows);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView folder = new TextView(act);
        folder.setText(getString(R.string.save_to) + "  Downloads/" + Util.FOLDER);
        folder.setTextColor(getResources().getColor(R.color.sub));
        folder.setTextSize(13);
        folder.setPadding(0, dp(12), 0, dp(14));
        root.addView(folder);

        LinearLayout btns = new LinearLayout(act);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancelB = new TextView(act);
        cancelB.setText(R.string.cancel);
        cancelB.setTextColor(getResources().getColor(R.color.text));
        cancelB.setTextSize(16);
        cancelB.setTypeface(Typeface.DEFAULT_BOLD);
        cancelB.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable cbg = new android.graphics.drawable.GradientDrawable();
        cbg.setColor(0x00000000);
        cbg.setCornerRadius(dp(28));
        cbg.setStroke(dp(2), getResources().getColor(R.color.sub));
        cancelB.setBackground(cbg);
        TextView okB = new TextView(act);
        okB.setText(R.string.download);
        okB.setTextColor(0xFFFFFFFF);
        okB.setTextSize(17);
        okB.setTypeface(Typeface.DEFAULT_BOLD);
        okB.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable obg = new android.graphics.drawable.GradientDrawable();
        obg.setColor(getResources().getColor(R.color.accent));
        obg.setCornerRadius(dp(28));
        okB.setBackground(obg);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, dp(56), 1f);
        cl.setMargins(0, 0, dp(10), 0);
        btns.addView(cancelB, cl);
        btns.addView(okB, new LinearLayout.LayoutParams(0, dp(56), 1.4f));
        root.addView(btns);

        AlertDialog dialog = new AlertDialog.Builder(act).setView(root).create();
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));

        Runnable render = new Runnable() {
            @Override public void run() {
                rows.removeAllViews();
                boolean single = options.size() == 1 && !DownloadStore.KIND_HLS.equals(options.get(0).kind)
                        && !DownloadStore.KIND_DASH.equals(options.get(0).kind);
                for (int i = 0; i < options.size(); i++) {
                    Option o = options.get(i);
                    String sz = o.size > 0 ? Util.formatBytes(o.size) : getString(R.string.size_unknown);
                    if (single) {
                        TextView nm = new TextView(act);
                        nm.setText(o.label);
                        nm.setTextColor(getResources().getColor(R.color.text));
                        nm.setTextSize(16);
                        nm.setTypeface(Typeface.DEFAULT_BOLD);
                        TextView sv2 = new TextView(act);
                        sv2.setText(sz);
                        sv2.setTextColor(getResources().getColor(R.color.sub));
                        sv2.setTextSize(14);
                        rows.addView(nm);
                        rows.addView(sv2);
                        continue;
                    }
                    final int idx = i;
                    boolean on = idx == sel[0];
                    LinearLayout row = new LinearLayout(act);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(14), dp(12), dp(14), dp(12));
                    android.graphics.drawable.GradientDrawable rbg = new android.graphics.drawable.GradientDrawable();
                    rbg.setColor(getResources().getColor(on ? R.color.accent : R.color.card2));
                    rbg.setCornerRadius(dp(16));
                    if (!on) rbg.setStroke(dp(1), getResources().getColor(R.color.border));
                    row.setBackground(rbg);
                    View dot = new View(act);
                    android.graphics.drawable.GradientDrawable dbg = new android.graphics.drawable.GradientDrawable();
                    dbg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                    dbg.setColor(on ? 0xFFFFFFFF : 0x00000000);
                    dbg.setStroke(dp(2), on ? 0xFFFFFFFF : getResources().getColor(R.color.sub));
                    dot.setBackground(dbg);
                    row.addView(dot, new LinearLayout.LayoutParams(dp(18), dp(18)));
                    TextView lb = new TextView(act);
                    lb.setText(o.note == null ? o.label : o.label + " \u00b7 " + o.note);
                    lb.setTextColor(on ? 0xFFFFFFFF : getResources().getColor(R.color.text));
                    lb.setTextSize(15);
                    lb.setTypeface(Typeface.DEFAULT_BOLD);
                    lb.setPadding(dp(12), 0, dp(12), 0);
                    row.addView(lb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    TextView sz2 = new TextView(act);
                    sz2.setText(sz);
                    sz2.setTextColor(on ? 0xFFFFFFFF : getResources().getColor(R.color.sub));
                    sz2.setTextSize(13);
                    row.addView(sz2);
                    row.setOnClickListener(v -> { sel[0] = idx; run(); });
                    LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rl.setMargins(0, 0, 0, dp(8));
                    rows.addView(row, rl);
                }
            }
        };
        render.run();
        cancelB.setOnClickListener(v -> dialog.dismiss());
        okB.setOnClickListener(v -> {
            int which = sel[0];
            if (which < 0 || which >= options.size()) return;
            Option o = options.get(which);
            DownloadStore.Item it = new DownloadStore.Item();
            it.id = DownloadService.newId();
            it.url = o.url;
            it.kind = o.kind;
            WebView pageW = web();
            it.referer = pageW == null ? null : pageW.getUrl();
            it.name = o.kind.equals(DownloadStore.KIND_HLS)
                    ? Util.ensureExt("video-" + it.id, ".ts")
                    : o.kind.equals(DownloadStore.KIND_DASH)
                    ? Util.ensureExt("video-" + it.id, ".mp4")
                    : (o.name != null ? o.name : Util.guessFilename(o.url, null));
            it.total = o.size;
            it.createdAt = System.currentTimeMillis();
            DownloadService.enqueue(act, it);
            Toast.makeText(act, R.string.download_started, Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        });
        dialog.show();
        dialog.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                ViewGroup.LayoutParams.WRAP_CONTENT);

        WebView probeWeb = web();
        final String pageUrl = probeWeb == null ? null : probeWeb.getUrl();
        new Thread(() -> {
            List<Option> resolved = new ArrayList<>(options);
            for (int i = 0; i < options.size(); i++) {
                Option o = options.get(i);
                try {
                    if (DownloadStore.KIND_HLS.equals(o.kind)) {
                        M3U8.Playlist pl = M3U8.fetch(o.url, pageUrl);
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
                    } else if (DownloadStore.KIND_DASH.equals(o.kind)) {
                        Dash.Manifest dm = Dash.fetch(o.url, pageUrl);
                        int at = resolved.indexOf(o);
                        if (dm.drm) {
                            o.label = o.label + " (protected)";
                        } else if (dm.live) {
                            o.label = o.label + " (live)";
                        } else {
                            List<Option> found = new ArrayList<>();
                            for (Dash.Variant dv : dm.variants) {
                                boolean usable = !dv.segments.isEmpty() || (dv.baseUrl != null && dv.initUrl == null);
                                if (!usable || dv.height <= 0 && dv.hasAudio) continue; // audio-only tracks are not offered as video
                                Option vo = new Option();
                                vo.kind = DownloadStore.KIND_DASH;
                                vo.url = Dash.withVariant(o.url, dv.id);
                                vo.label = dv.label;
                                vo.note = dv.hasAudio ? null : getString(R.string.dash_video_only);
                                found.add(vo);
                            }
                            if (!found.isEmpty()) {
                                resolved.remove(o);
                                resolved.addAll(at, found);
                            } else {
                                o.label = o.label + " (" + getString(R.string.dash_unsupported) + ")";
                            }
                        }
                    } else if (o.size <= 0) {
                        java.net.HttpURLConnection c =
                                DownloadTask.openScoped(o.url, "HEAD", pageUrl, null, 8000);
                        long len = c.getContentLengthLong();
                        c.disconnect();
                        if (len > 0) o.size = len;
                    }
                } catch (Exception ignored) {
                }
            }
            ui.post(() -> {
                if (!dialog.isShowing()) return;
                String keep = sel[0] >= 0 && sel[0] < options.size() ? options.get(sel[0]).url : null;
                options.clear();
                options.addAll(resolved);
                int ni = 0;
                for (int k = 0; k < options.size(); k++)
                    if (options.get(k).url.equals(keep)) ni = k;
                sel[0] = ni;
                render.run();
            });
        }, "quality-probe").start();
    }

    static boolean isAudioUrl(String url) {
        String u = url.toLowerCase(Locale.US);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        return u.endsWith(".mp3") || u.endsWith(".m4a") || u.endsWith(".aac") || u.endsWith(".ogg");
    }

    private String rowText(Option o) {
        return o.label + "\n" + (o.size > 0 ? Util.formatBytes(o.size) : getString(R.string.size_unknown));
    }
}
