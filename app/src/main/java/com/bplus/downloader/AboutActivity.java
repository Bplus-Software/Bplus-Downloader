package com.bplus.downloader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class AboutActivity extends Activity {

    private static final int[] APP_DESC = {R.string.about_d_player, R.string.about_d_share,
            R.string.about_d_tweaks, R.string.about_d_cad, R.string.about_this_app};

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

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(8), dp(16), dp(8));
        ImageButton back = new ImageButton(this);
        back.setImageResource(R.drawable.ic_back);
        back.setBackgroundResource(android.R.drawable.screen_background_dark_transparent);
        back.setOnClickListener(v -> finish());
        header.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView title = text(getString(R.string.about_title), 0xFFF0F2F5, 20, true);
        title.setGravity(Gravity.END);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        outer.addView(header, new LinearLayout.LayoutParams(-1, dp(56)));

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(28));
        scroll.addView(root);
        outer.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(outer);

        // logo + name + version
        TextView logo = text("B+", 0xFFFF6A13, 34, true);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(round(0xFF21252E, 24, 0xFFFF6A13, 2));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(88), dp(88));
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        llp.setMargins(0, dp(8), 0, dp(10));
        root.addView(logo, llp);
        TextView name = text(getString(R.string.app_name), 0xFFF0F2F5, 22, true);
        name.setGravity(Gravity.CENTER);
        root.addView(name);
        TextView ver = text(getString(R.string.about_version) + " " + versionName(), 0xFF969CA4, 14, false);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, dp(4), 0, dp(16));
        root.addView(ver);

        // developer card
        LinearLayout dev = card();
        dev.addView(text(getString(R.string.about_developer), 0xFF969CA4, 13, false));
        dev.addView(text(getString(R.string.about_dev_name), 0xFFF0F2F5, 18, true));
        TextView mail = text("basem.sadoun@gmail.com", 0xFF969CA4, 14, false);
        mail.setPadding(0, dp(4), 0, 0);
        dev.addView(mail);
        root.addView(dev, cardLp());

        // prayer
        LinearLayout pr = card();
        TextView prayer = text(getString(R.string.about_prayer), 0xFFF0F2F5, 15, false);
        prayer.setGravity(Gravity.CENTER);
        pr.addView(prayer);
        root.addView(pr, cardLp());

        // programs
        root.addView(sectionTitle(getString(R.string.about_programs)));
        for (int i = 0; i < AboutLinks.APPS.length; i++) {
            final String url = AboutLinks.APPS[i][1];
            boolean cur = i == AboutLinks.APPS.length - 1;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setBackground(round(0xFF1A1D24, 14, cur ? 0xFF2F7DFF : 0, cur ? 2 : 0));
            TextView chip = text("GitHub", 0xFF2F7DFF, 13, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(14), dp(6), dp(14), dp(6));
            chip.setBackground(round(0, 16, 0xFF2F7DFF, 2));
            row.addView(chip);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(12), 0, 0, 0);
            TextView n = text(AboutLinks.APPS[i][0], 0xFFF0F2F5, 16, true);
            n.setGravity(Gravity.END);
            TextView d = text(getString(APP_DESC[i]), 0xFF969CA4, 13, false);
            d.setGravity(Gravity.END);
            col.addView(n);
            col.addView(d);
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
            row.setOnClickListener(v -> open(url));
            root.addView(row, cardLp());
        }

        // contact
        root.addView(sectionTitle(getString(R.string.about_contact)));
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        String[] labels = {getString(R.string.btn_mail), getString(R.string.btn_facebook),
                getString(R.string.btn_youtube), "GitHub"};
        String[] urls = {AboutLinks.EMAIL, AboutLinks.FACEBOOK, AboutLinks.YOUTUBE, AboutLinks.GITHUB_ORG};
        for (int i = 0; i < 4; i++) {
            final String u = urls[i];
            TextView bt = text(labels[i], 0xFFF0F2F5, 14, true);
            bt.setGravity(Gravity.CENTER);
            bt.setBackground(round(0xFF21252E, 14, 0xFF303540, 2));
            bt.setOnClickListener(v -> open(u));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(52), 1f);
            lp.setMargins(dp(4), 0, dp(4), 0);
            btns.addView(bt, lp);
        }
        root.addView(btns);

        // filter list credit (lists are downloaded on the device, not bundled)
        TextView credit = text(getString(R.string.about_lists_credit) + "\n" + getString(R.string.about_torrent_credit), 0xFF969CA4, 12, false);
        credit.setPadding(dp(8), dp(18), dp(8), 0);
        root.addView(credit);
    }

    private void open(String url) {
        try {
            Intent i = new Intent(url.startsWith("mailto:") ? Intent.ACTION_SENDTO : Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, R.string.about_no_app, Toast.LENGTH_LONG).show();
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private TextView text(String s, int color, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView sectionTitle(String s) {
        TextView t = text(s, 0xFF2F7DFF, 15, true);
        t.setGravity(Gravity.END);
        t.setPadding(dp(4), dp(18), dp(4), dp(8));
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setBackground(round(0xFF1A1D24, 16, 0, 0));
        return c;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(8));
        return lp;
    }

    private GradientDrawable round(int fill, int radiusDp, int stroke, int strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) g.setStroke(dp(strokeDp), stroke);
        return g;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
