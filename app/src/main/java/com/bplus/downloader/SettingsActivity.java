package com.bplus.downloader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.EditText;
import android.widget.Toast;

public class SettingsActivity extends Activity {

    private LinearLayout root;

    @Override
    protected void attachBaseContext(Context newBase) {
        Prefs.init(newBase);
        super.attachBaseContext(MainActivity.applyLanguage(newBase));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.init(this);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(0xFF0F1115);

        // header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(8), dp(16), dp(8));
        ImageButton back = new ImageButton(this);
        back.setImageResource(R.drawable.ic_back);
        back.setBackgroundResource(android.R.drawable.screen_background_dark_transparent);
        back.setOnClickListener(v -> finish());
        header.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView title = new TextView(this);
        title.setText(R.string.settings_title);
        title.setTextColor(0xFFF0F2F5);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.END);
        header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        outer.addView(header, new LinearLayout.LayoutParams(-1, dp(56)));

        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(4), dp(12), dp(24));
        scroll.addView(root);
        outer.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(outer);

        build();
    }

    private void build() {
        root.removeAllViews();

        section(getString(R.string.sec_download));
        choiceRow(R.string.set_concurrent, String.valueOf(Prefs.concurrent()),
                new String[]{"1", "2", "3", "4", "5"}, i -> Prefs.concurrent(i + 1));
        choiceRow(R.string.set_parts, String.valueOf(Prefs.parts()),
                new String[]{"1", "2", "4", "8", "16"},
                i -> Prefs.parts(new int[]{1, 2, 4, 8, 16}[i]));
        valueRow(R.string.set_folder, "Downloads/" + Util.FOLDER, null);
        toggleRow(R.string.set_wifi_only, Prefs.wifiOnly(), Prefs::wifiOnly);
        String[] speedNames = {getString(R.string.unlimited), "512 KB/s", "1 MB/s", "2 MB/s", "5 MB/s"};
        long[] speedVals = {0, 512 * 1024, 1024 * 1024, 2 * 1024 * 1024, 5 * 1024 * 1024};
        int cur = 0;
        for (int i = 0; i < speedVals.length; i++) if (Prefs.speedLimit() == speedVals[i]) cur = i;
        choiceRow(R.string.set_speed_limit, speedNames[cur], speedNames, i -> Prefs.speedLimit(speedVals[i]));
        toggleRow(R.string.set_notify, Prefs.notifyProgress(), Prefs::notifyProgress);
        valueRow(R.string.set_schedule, Prefs.schedMinutes() < 0 ? getString(R.string.off) : Scheduler.label(Prefs.schedMinutes()), v -> pickSchedule());
        valueRow(R.string.pause_all, "", v -> {
            DownloadService.action(this, DownloadService.ACTION_PAUSE_ALL, null);
            Toast.makeText(this, R.string.pause_all_done, Toast.LENGTH_SHORT).show();
        });
        valueRow(R.string.resume_all, "", v -> {
            DownloadService.action(this, DownloadService.ACTION_RESUME_ALL, null);
            Toast.makeText(this, R.string.resume_all_done, Toast.LENGTH_SHORT).show();
        });

        section(getString(R.string.sec_browser));
        toggleRow(R.string.set_adblock, Prefs.adBlock(), Prefs::adBlock);
        toggleRow(R.string.set_yt_block, Prefs.ytBlock(), Prefs::ytBlock);
        toggleRow(R.string.set_popup, Prefs.popupBlock(), Prefs::popupBlock);
        toggleRow(R.string.set_trackers, Prefs.shieldTrackers(), on -> { Prefs.shieldTrackers(on); RulesStore.refreshForPrefs(this); });
        toggleRow(R.string.set_malware, Prefs.shieldMalware(), on -> { Prefs.shieldMalware(on); RulesStore.refreshForPrefs(this); });
        toggleRow(R.string.set_list_ar, Prefs.listAr(), on -> { Prefs.listAr(on); RulesStore.refreshForPrefs(this); });
        toggleRow(R.string.set_cookie_notices, Prefs.shieldCookies(), on -> { Prefs.shieldCookies(on); RulesStore.refreshForPrefs(this); });
        toggleRow(R.string.set_annoyances, Prefs.shieldAnnoy(), on -> { Prefs.shieldAnnoy(on); RulesStore.refreshForPrefs(this); });
        toggleRow(R.string.set_save_history, Prefs.saveHistory(), Prefs::saveHistory);
        toggleRow(R.string.set_restore_tabs, Prefs.restoreTabs(), Prefs::restoreTabs);

        section(getString(R.string.sec_torrents));
        valueRow(R.string.torrent_add, "", v -> TorrentUi.addDialog(this));
        toggleRow(R.string.torrent_wifi_only, Prefs.torrentWifiOnly(), Prefs::torrentWifiOnly);
        toggleRow(R.string.torrent_seed, Prefs.torrentSeed(), Prefs::torrentSeed);
        TextView warn = new TextView(this);
        warn.setText(R.string.torrent_note);
        warn.setTextColor(0xFFC8A03C);
        warn.setTextSize(12);
        warn.setPadding(dp(8), 0, dp(8), dp(8));
        root.addView(warn);

        section(getString(R.string.sec_advanced));
        toggleRow(R.string.set_rules_auto, Prefs.rulesAuto(), Prefs::rulesAuto);
        valueRow(R.string.rules_update_now, "", v -> {
            Toast.makeText(this, R.string.rules_updating, Toast.LENGTH_SHORT).show();
            RulesStore.updateAsync(this, ok -> runOnUiThread(() -> Toast.makeText(this,
                    ok ? R.string.rules_updated_ok : R.string.rules_updated_fail, Toast.LENGTH_SHORT).show()));
        });
        int[] upVals = {0, 50, 200, 1024};
        String[] upNames = new String[upVals.length];
        int upCur = 0;
        for (int i = 0; i < upVals.length; i++) {
            upNames[i] = TorrentManager.uploadLabel(this, upVals[i]);
            if (Prefs.torrentUploadKbps() == upVals[i]) upCur = i;
        }
        choiceRow(R.string.torrent_upload_limit, upNames[upCur], upNames, i -> {
            Prefs.torrentUploadKbps(upVals[i]);
            TorrentManager.applyPrefs();
        });
        toggleRow(R.string.torrent_dht, Prefs.torrentDht(), on -> { Prefs.torrentDht(on); TorrentManager.applyPrefs(); });
        valueRow(R.string.set_paused_sites, String.valueOf(Prefs.pausedSites().size()), v -> showPausedSites());

        section(getString(R.string.sec_home));
        String[] hm = {getString(R.string.home_google), getString(R.string.home_custom), getString(R.string.home_blank)};
        String[] hv = {"google", "custom", "blank"};
        int curHome = 0;
        for (int i = 0; i < hv.length; i++) if (hv[i].equals(Prefs.homeMode())) curHome = i;
        choiceRow(R.string.set_home_page, hm[curHome], hm, i -> { Prefs.homeMode(hv[i]); build(); });
        valueRow(R.string.set_home_address, Prefs.homeUrl().isEmpty() ? "-" : Prefs.homeUrl(), v -> {
            final EditText et = new EditText(this);
            et.setText(Prefs.homeUrl());
            et.setSingleLine(true);
            et.setHint("https://");
            new AlertDialog.Builder(this)
                    .setTitle(R.string.set_home_address)
                    .setView(et)
                    .setPositiveButton(R.string.save, (d, w) -> {
                        String n = Prefs.normalizeHome(et.getText().toString());
                        if (n == null) {
                            Prefs.homeMode("google");
                            Toast.makeText(this, R.string.home_bad_address, Toast.LENGTH_LONG).show();
                        } else {
                            Prefs.homeUrl(n);
                            Prefs.homeMode("custom");
                        }
                        build();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        });
        valueRow(R.string.home_use_current, "", v -> {
            String curUrl = null;
            try {
                org.json.JSONArray arr = new org.json.JSONArray(Prefs.sessionTabs());
                if (arr.length() > 0)
                    curUrl = arr.optString(Math.max(0, Math.min(Prefs.sessionActive(), arr.length() - 1)), "");
            } catch (Exception ignored) {
            }
            String n = Prefs.normalizeHome(curUrl);
            if (n == null) {
                Toast.makeText(this, R.string.home_bad_address, Toast.LENGTH_SHORT).show();
                return;
            }
            Prefs.homeUrl(n);
            Prefs.homeMode("custom");
            Toast.makeText(this, R.string.home_saved, Toast.LENGTH_SHORT).show();
            build();
        });
        toggleRow(R.string.set_new_tab_home, Prefs.newTabHome(), Prefs::newTabHome);
        toggleRow(R.string.set_start_home, Prefs.startHome(), Prefs::startHome);

        section(getString(R.string.sec_general));
        String[] langs = {getString(R.string.lang_system), "العربية", "English"};
        String[] langVals = {"", "ar", "en"};
        int curLang = 0;
        for (int i = 0; i < langVals.length; i++) if (langVals[i].equals(Prefs.language())) curLang = i;
        choiceRow(R.string.set_language, langs[curLang], langs, i -> {
            Prefs.language(langVals[i]);
            recreate();
        });
        valueRow(R.string.set_updates, "", v -> {
            Toast.makeText(this, R.string.update_checking, Toast.LENGTH_SHORT).show();
            UpdateChecker.checkNow(this);
        });
        valueRow(R.string.about_title, "", v -> startActivity(new android.content.Intent(this, AboutActivity.class)));
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (req == TorrentUi.REQ_PICK && res == RESULT_OK && data != null && data.getData() != null) {
            TorrentUi.addUri(this, data.getData());
        }
    }

    private void pickSchedule() {
        final String[] opts = {getString(R.string.off), getString(R.string.sched_set_time)};
        new AlertDialog.Builder(this)
                .setTitle(R.string.sched_hint)
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        Prefs.schedMinutes(-1);
                        Scheduler.cancel(this);
                        DownloadService.action(this, DownloadService.ACTION_RELEASE_SCHEDULED, null);
                        build();
                    } else {
                        int cur = Prefs.schedMinutes() < 0 ? 120 : Prefs.schedMinutes();
                        new android.app.TimePickerDialog(this, (tp, h, m) -> {
                            Prefs.schedMinutes(h * 60 + m);
                            Scheduler.cancel(this);
                            boolean waiting = false;
                            for (DownloadStore.Item it : DownloadStore.get(this).list())
                                if (DownloadStore.ST_SCHEDULED.equals(it.state)) waiting = true;
                            if (waiting) Scheduler.arm(this, Scheduler.dueFor(System.currentTimeMillis()));
                            build();
                        }, cur / 60, cur % 60, true).show();
                    }
                })
                .show();
    }

    private void showPausedSites() {
        final java.util.List<String> sites = Prefs.pausedSites();
        if (sites.isEmpty()) {
            Toast.makeText(this, R.string.no_paused_sites, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.paused_sites_hint)
                .setItems(sites.toArray(new String[0]), (d, which) -> {
                    Prefs.resumeSite(sites.get(which));
                    Toast.makeText(this, R.string.adblock_on_site, Toast.LENGTH_SHORT).show();
                    build();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void section(String name) {
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextColor(0xFF2F7DFF);
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(8), dp(18), dp(8), dp(6));
        t.setLayoutParams(lp);
        root.addView(t);
    }

    private interface IntPicked { void pick(int index); }
    private interface Toggled { void set(boolean on); }
    private interface Tapped { void tap(View v); }

    private void choiceRow(int labelRes, String value, String[] options, IntPicked picked) {
        TextView val = valueText(value);
        row(getString(labelRes), val, v ->
                new AlertDialog.Builder(this)
                        .setTitle(labelRes)
                        .setItems(options, (d, which) -> {
                            picked.pick(which);
                            val.setText(options[which]);
                        })
                        .show());
    }

    private void valueRow(int labelRes, String value, Tapped tapped) {
        row(getString(labelRes), valueText(value),
                tapped == null ? null : v -> tapped.tap(v));
    }

    private void toggleRow(int labelRes, boolean on, Toggled toggled) {
        LinearLayout row = baseRow();
        TextView label = labelText(getString(labelRes));
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener((b, checked) -> toggled.set(checked));
        row.addView(sw);
        root.addView(row);
    }

    private void row(String label, TextView value, View.OnClickListener click) {
        LinearLayout row = baseRow();
        TextView l = labelText(label);
        row.addView(l, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(value);
        if (click != null) row.setOnClickListener(click);
        root.addView(row);
    }

    private LinearLayout baseRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), 0, dp(16), 0);
        row.setBackgroundResource(R.drawable.bg_card_round);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(56));
        lp.setMargins(0, 0, 0, dp(8));
        row.setLayoutParams(lp);
        return row;
    }

    private TextView labelText(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0xFFF0F2F5);
        t.setTextSize(15);
        return t;
    }

    private TextView valueText(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0xFF969CA4);
        t.setTextSize(14);
        return t;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
