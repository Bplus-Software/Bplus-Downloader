package com.bplus.downloader;

import android.Manifest;
import android.app.Activity;
import android.app.Fragment;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.Locale;

public class MainActivity extends Activity {

    private BrowserFragment browserFragment;
    private DownloadsFragment downloadsFragment;
    private boolean showingBrowser = true;

    @Override
    protected void attachBaseContext(Context newBase) {
        Prefs.init(newBase);
        super.attachBaseContext(applyLanguage(newBase));
    }

    static Context applyLanguage(Context base) {
        String lang = Prefs.language();
        if (lang == null || lang.isEmpty()) return base;
        Locale locale = new Locale(lang);
        Locale.setDefault(locale);
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(locale);
        config.setLayoutDirection(locale);
        return base.createConfigurationContext(config);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Prefs.init(this);
        AdBlocker.load(this);
        RulesStore.loadAsync(this);
        RulesStore.maybeUpdate(this);
        setContentView(R.layout.activity_main);

        if (savedInstanceState != null) {
            browserFragment = (BrowserFragment) getFragmentManager().findFragmentByTag("browser");
            downloadsFragment = (DownloadsFragment) getFragmentManager().findFragmentByTag("downloads");
        }
        if (browserFragment == null || downloadsFragment == null) {
            browserFragment = new BrowserFragment();
            downloadsFragment = new DownloadsFragment();
            // The browser is added first and never hidden: Downloads and the overlay pages sit
            // on top of it, so the page keeps loading and playing underneath.
            getFragmentManager().beginTransaction()
                    .add(R.id.container, browserFragment, "browser")
                    .add(R.id.container, downloadsFragment, "downloads")
                    .hide(downloadsFragment)
                    .commit();
        }
        getFragmentManager().addOnBackStackChangedListener(this::tintNav);

        findViewById(R.id.navBrowser).setOnClickListener(v -> { closeAllOverlays(); show(true); });
        findViewById(R.id.navDownloads).setOnClickListener(v -> { closeAllOverlays(); show(false); });
        findViewById(R.id.navSettings).setOnClickListener(v -> {
            if (getFragmentManager().getBackStackEntryCount() == 0) openOverlay(new SettingsActivity());
        });
        tintNav();

        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
            }
        }

        // resume anything interrupted last session
        DownloadService.action(this, DownloadService.ACTION_RECONCILE, null);

        if (Prefs.autoUpdate()) UpdateChecker.checkInBackground(this);

        handleViewIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleViewIntent(intent);
    }

    private void handleViewIntent(Intent intent) {
        if (intent == null) return;
        if (TorrentUi.handleIntent(this, intent)) return;
        Uri data = intent.getData();
        if (data != null && Intent.ACTION_VIEW.equals(intent.getAction())) {
            show(true);
            browserFragment.load(data.toString());
        }
    }

    private void show(boolean browser) {
        showingBrowser = browser;
        Fragment show = browser ? browserFragment : downloadsFragment;
        Fragment hide = browser ? downloadsFragment : browserFragment;
        if (browser) getFragmentManager().beginTransaction().hide(downloadsFragment).commit();
        else getFragmentManager().beginTransaction().show(downloadsFragment).commit();
        tintNav();
    }

    /** Settings, History, About: pages on top of the browser, inside this activity. */
    void openOverlay(OverlayPage page) {
        if (isFinishing()) return;
        getFragmentManager().beginTransaction()
                .add(R.id.container, page)
                .addToBackStack(null)
                .commitAllowingStateLoss();
    }

    void closeOverlay(OverlayPage page) {
        if (getFragmentManager().getBackStackEntryCount() > 0) getFragmentManager().popBackStack();
    }

    private void closeAllOverlays() {
        getFragmentManager().popBackStack(null, android.app.FragmentManager.POP_BACK_STACK_INCLUSIVE);
    }

    void openUrlFromOverlay(String url) {
        closeAllOverlays();
        show(true);
        browserFragment.load(url);
    }

    // ---- fullscreen video (needed for Picture-in-Picture) ----
    private android.view.View customView;
    private android.webkit.WebChromeClient.CustomViewCallback customCb;
    private android.widget.FrameLayout customHolder;

    void showCustomView(android.view.View v, android.webkit.WebChromeClient.CustomViewCallback cb) {
        if (customView != null) { cb.onCustomViewHidden(); return; }
        customView = v;
        customCb = cb;
        customHolder = new android.widget.FrameLayout(this);
        customHolder.setBackgroundColor(0xFF000000);
        customHolder.setClickable(true);
        customHolder.addView(v, new android.widget.FrameLayout.LayoutParams(-1, -1));
        ((android.view.ViewGroup) findViewById(android.R.id.content)).addView(customHolder,
                new android.widget.FrameLayout.LayoutParams(-1, -1));
        getWindow().getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                        | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    void hideCustomView() {
        if (customView == null) return;
        ((android.view.ViewGroup) findViewById(android.R.id.content)).removeView(customHolder);
        customHolder.removeAllViews();
        customHolder = null;
        customView = null;
        getWindow().getDecorView().setSystemUiVisibility(0);
        android.webkit.WebChromeClient.CustomViewCallback cb = customCb;
        customCb = null;
        if (cb != null) cb.onCustomViewHidden();
    }

    boolean isFullscreenVideo() { return customView != null; }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (customView != null && Build.VERSION.SDK_INT >= 26) {
            try {
                enterPictureInPictureMode(new android.app.PictureInPictureParams.Builder()
                        .setAspectRatio(new android.util.Rational(16, 9)).build());
            } catch (Exception ignored) {
                // PiP not allowed on this device or turned off for the app
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // the PiP window was closed, or the screen went off: leave fullscreen
        if (customView != null && !isInPip()) hideCustomView();
    }

    private boolean isInPip() {
        return Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode();
    }

    private void tintNav() {
        int active = 0xFF3F8CFF, idle = 0xFF98A2B8;
        boolean overlay = getFragmentManager().getBackStackEntryCount() > 0;
        boolean b = showingBrowser && !overlay, d = !showingBrowser && !overlay;
        ((ImageView) findViewById(R.id.navBrowserIcon)).setColorFilter(b ? active : idle);
        ((TextView) findViewById(R.id.navBrowserText)).setTextColor(b ? active : idle);
        ((ImageView) findViewById(R.id.navDownloadsIcon)).setColorFilter(d ? active : idle);
        ((TextView) findViewById(R.id.navDownloadsText)).setTextColor(d ? active : idle);
        ((ImageView) findViewById(R.id.navSettingsIcon)).setColorFilter(overlay ? active : idle);
        ((TextView) findViewById(R.id.navSettingsText)).setTextColor(overlay ? active : idle);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == TorrentUi.REQ_PICK && res == RESULT_OK && data != null && data.getData() != null) {
            TorrentUi.addUri(this, data.getData());
        }
    }

    @Override
    public void onBackPressed() {
        if (customView != null) { hideCustomView(); return; }
        if (getFragmentManager().getBackStackEntryCount() > 0) {
            getFragmentManager().popBackStack();
            return;
        }
        if (showingBrowser && browserFragment.handleBack()) {
            return;
        }
        if (!showingBrowser) {
            show(true);
            return;
        }
        super.onBackPressed();
    }
}
