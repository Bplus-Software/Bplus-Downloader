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

        browserFragment = new BrowserFragment();
        downloadsFragment = new DownloadsFragment();
        getFragmentManager().beginTransaction()
                .add(R.id.container, downloadsFragment, "downloads")
                .add(R.id.container, browserFragment, "browser")
                .hide(downloadsFragment)
                .commit();

        findViewById(R.id.navBrowser).setOnClickListener(v -> show(true));
        findViewById(R.id.navDownloads).setOnClickListener(v -> show(false));
        findViewById(R.id.navSettings).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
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
        getFragmentManager().beginTransaction().hide(hide).show(show).commit();
        tintNav();
    }

    private void tintNav() {
        int active = 0xFF2F7DFF, idle = 0xFF969CA4;
        ((ImageView) findViewById(R.id.navBrowserIcon)).setColorFilter(showingBrowser ? active : idle);
        ((TextView) findViewById(R.id.navBrowserText)).setTextColor(showingBrowser ? active : idle);
        ((ImageView) findViewById(R.id.navDownloadsIcon)).setColorFilter(showingBrowser ? idle : active);
        ((TextView) findViewById(R.id.navDownloadsText)).setTextColor(showingBrowser ? idle : active);
        ((ImageView) findViewById(R.id.navSettingsIcon)).setColorFilter(idle);
        ((TextView) findViewById(R.id.navSettingsText)).setTextColor(idle);
    }

    @Override
    public void onBackPressed() {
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
