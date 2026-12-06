package com.bplus.downloader;

import android.app.AlertDialog;
import android.app.Fragment;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.graphics.Typeface;
import java.util.ArrayList;
import java.util.List;

public class DownloadsFragment extends Fragment implements DownloadService.Listener {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ListView list;
    private TextView empty, speedBar, tabActive, tabFinished;
    private boolean showFinished = false;
    private final Adapter adapter = new Adapter();
    private DownloadStore store;
    private TextView btnClear;

    @Override
    public View onCreateView(LayoutInflater inf, ViewGroup c, Bundle b) {
        View v = inf.inflate(R.layout.fragment_downloads, c, false);
        v.setBackgroundColor(0xFF0F1424); // opaque: it sits on top of the (still running) browser
        v.setClickable(true);
        store = DownloadStore.get(getActivity());
        list = v.findViewById(R.id.listDownloads);
        empty = v.findViewById(R.id.emptyView);
        speedBar = v.findViewById(R.id.speedBar);
        tabActive = v.findViewById(R.id.tabActive);
        tabFinished = v.findViewById(R.id.tabFinished);

        list.setAdapter(adapter);
        tabActive.setOnClickListener(x -> selectTab(false));
        tabFinished.setOnClickListener(x -> selectTab(true));
        v.findViewById(R.id.btnSettings).setOnClickListener(x ->
                startActivity(new Intent(getActivity(), SettingsActivity.class)));

        final android.widget.EditText paste = v.findViewById(R.id.pasteLink);
        final Runnable go = () -> pasteDownload(paste);
        v.findViewById(R.id.pasteGo).setOnClickListener(x -> go.run());
        paste.setOnEditorActionListener((tv, id, ev) -> { go.run(); return true; });

        btnClear = v.findViewById(R.id.btnClearDone);
        btnClear.setOnClickListener(x -> new AlertDialog.Builder(getActivity())
                .setTitle(R.string.clear_done_q)
                .setMessage(R.string.clear_done_msg)
                .setPositiveButton(R.string.clear_done, (d, w) -> {
                    for (DownloadStore.Item it : store.list())
                        if (DownloadStore.ST_DONE.equals(it.state)) store.delete(it.id);
                    DownloadService.notifyChanged(getActivity());
                    refresh();
                })
                .setNegativeButton(R.string.cancel, null)
                .show());

        selectTab(false);

        list.setOnItemClickListener((parent, view, pos, id) -> {
            Object o = adapter.items.get(pos);
            if (o instanceof DownloadStore.Item && DownloadStore.ST_DONE.equals(((DownloadStore.Item) o).state))
                openItem((DownloadStore.Item) o);
        });
        list.setOnItemLongClickListener((parent, view, pos, id) -> {
            Object o = adapter.items.get(pos);
            if (!(o instanceof DownloadStore.Item)) return true;
            DownloadStore.Item it = (DownloadStore.Item) o;
            if (DownloadStore.ST_DONE.equals(it.state)) {
                showDoneMenu(it);
                return true;
            }
            String[] actions = {
                    getString(R.string.resume), getString(R.string.pause), getString(R.string.delete)};
            new AlertDialog.Builder(getActivity())
                    .setTitle(it.name)
                    .setItems(actions, (d, which) -> {
                        if (which == 0) DownloadService.action(getActivity(), DownloadService.ACTION_RESUME, it.id);
                        else if (which == 1) DownloadService.action(getActivity(), DownloadService.ACTION_PAUSE, it.id);
                        else DownloadService.action(getActivity(), DownloadService.ACTION_DELETE, it.id);
                    })
                    .show();
            return true;
        });
        return v;
    }

    private void selectTab(boolean finished) {
        showFinished = finished;
        int sel = 0xFF3F8CFF, idleBg = 0x00000000;
        tabActive.setBackgroundResource(finished ? 0 : R.drawable.bg_tab_sel);
        tabFinished.setBackgroundResource(finished ? R.drawable.bg_tab_sel : 0);
        tabActive.setTextColor(finished ? 0xFF98A2B8 : 0xFFFFFFFF);
        tabFinished.setTextColor(finished ? 0xFFFFFFFF : 0xFF98A2B8);
        refresh();
    }

    @Override
    public void onResume() {
        super.onResume();
        DownloadService.addListener(this);
        refresh();
    }

    @Override
    public void onPause() {
        DownloadService.removeListener(this);
        super.onPause();
    }

    @Override
    public void onChanged() {
        ui.post(this::refresh);
    }

    private void refresh() {
        if (store == null) return;
        List<DownloadStore.Item> all = store.list();
        List<DownloadStore.Item> filtered = new ArrayList<>();
        long totalSpeed = 0;
        boolean anyRunning = false;
        for (DownloadStore.Item it : all) {
            boolean done = DownloadStore.ST_DONE.equals(it.state);
            if (done == showFinished) filtered.add(it);
            if (DownloadStore.ST_RUNNING.equals(it.state)) {
                anyRunning = true;
                totalSpeed += it.speed;
            }
        }
        List<Object> rows = new ArrayList<>();
        if (showFinished) {
            int[] order = {Util.T_VIDEO, Util.T_AUDIO, Util.T_APP, Util.T_PDF, Util.T_OTHER};
            int[] titles = {R.string.sec_video, R.string.sec_audio, R.string.sec_apps,
                    R.string.sec_pdf, R.string.sec_other};
            for (int k = 0; k < order.length; k++) {
                List<DownloadStore.Item> g = new ArrayList<>();
                for (DownloadStore.Item it : filtered) if (Util.typeOf(it.name) == order[k]) g.add(it);
                if (g.isEmpty()) continue;
                rows.add(new Header(getString(titles[k]), g.size()));
                rows.addAll(g);
            }
        } else {
            rows.addAll(filtered);
        }
        adapter.items = rows;
        if (btnClear != null) btnClear.setVisibility(showFinished && !filtered.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
        empty.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
        if (anyRunning && !showFinished) {
            speedBar.setText(getString(R.string.total_speed) + " " + Util.formatSpeed(totalSpeed));
            speedBar.setVisibility(View.VISIBLE);
        } else {
            speedBar.setVisibility(View.GONE);
        }
    }

    private static class Header {
        final String title;
        final int count;
        Header(String t, int c) { title = t; count = c; }
    }

    private void openItem(DownloadStore.Item it) {
        int r = Util.openFile(getActivity(), it);
        if (r == 1) Toast.makeText(getActivity(), R.string.file_missing, Toast.LENGTH_SHORT).show();
        else if (r == 2) Toast.makeText(getActivity(), R.string.no_app, Toast.LENGTH_SHORT).show();
    }

    private void showDoneMenu(DownloadStore.Item it) {
        android.app.Activity act = getActivity();
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(12));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(getResources().getColor(R.color.card));
        bg.setCornerRadii(new float[]{dp(24), dp(24), dp(24), dp(24), 0, 0, 0, 0});
        root.setBackground(bg);
        TextView title = new TextView(act);
        title.setText(it.name);
        title.setTextColor(getResources().getColor(R.color.text));
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        root.addView(title);
        TextView sub = new TextView(act);
        sub.setText(Util.formatBytes(it.downloaded));
        sub.setTextColor(getResources().getColor(R.color.sub));
        sub.setTextSize(13);
        sub.setPadding(0, dp(2), 0, dp(10));
        root.addView(sub);
        View div = new View(act);
        div.setBackgroundColor(getResources().getColor(R.color.border));
        root.addView(div, new LinearLayout.LayoutParams(-1, dp(1)));
        android.app.Dialog dlg = new android.app.Dialog(act);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        dlg.setContentView(root);
        int[] labels = {R.string.open, R.string.open_folder, R.string.remove_from_list, R.string.delete_file};
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView row = new TextView(act);
            row.setText(labels[i]);
            row.setTextSize(17);
            row.setTypeface(Typeface.DEFAULT_BOLD);
            row.setTextColor(i == 3 ? getResources().getColor(R.color.red) : getResources().getColor(R.color.text));
            row.setPadding(0, dp(16), 0, dp(16));
            row.setOnClickListener(x -> {
                dlg.dismiss();
                if (idx == 0) openItem(it);
                else if (idx == 1) Util.openFolder(act);
                else if (idx == 2) DownloadService.action(act, DownloadService.ACTION_DELETE, it.id);
                else confirmDelete(it);
            });
            root.addView(row, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
        dlg.show();
        dlg.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlg.getWindow().setGravity(Gravity.BOTTOM);
    }

    private void confirmDelete(DownloadStore.Item it) {
        new AlertDialog.Builder(getActivity())
                .setTitle(R.string.delete_file_q)
                .setMessage(it.name + "\n" + getString(R.string.delete_file_msg))
                .setPositiveButton(R.string.delete, (d, w) -> {
                    boolean gone = Util.deleteFile(getActivity(), it);
                    if (!gone && Util.locate(getActivity(), it) != null) {
                        Toast.makeText(getActivity(), R.string.state_error, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    DownloadService.action(getActivity(), DownloadService.ACTION_DELETE, it.id);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** "Paste a link" bar: starts a download from a typed or pasted web link. */
    private void pasteDownload(android.widget.EditText box) {
        String u = box.getText().toString().trim();
        String lu = u.toLowerCase(java.util.Locale.US);
        if (!(lu.startsWith("http://") || lu.startsWith("https://")) || u.indexOf(' ') >= 0) {
            Toast.makeText(getActivity(), R.string.paste_bad_link, Toast.LENGTH_SHORT).show();
            return;
        }
        DownloadStore.Item it = new DownloadStore.Item();
        it.id = DownloadService.newId();
        it.url = u;
        String mk = BrowserFragment.manifestKind(u);
        it.kind = mk != null ? mk : DownloadStore.KIND_DIRECT;
        it.name = DownloadStore.KIND_HLS.equals(it.kind) ? Util.ensureExt("video-" + it.id, ".ts")
                : DownloadStore.KIND_DASH.equals(it.kind) ? Util.ensureExt("video-" + it.id, ".mp4")
                : Util.guessFilename(u, null);
        it.total = -1;
        it.createdAt = System.currentTimeMillis();
        DownloadService.enqueue(getActivity(), it);
        box.setText("");
        Toast.makeText(getActivity(), R.string.paste_started, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private class Adapter extends BaseAdapter {
        List<Object> items = new ArrayList<>();

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return items.get(i) instanceof Header ? 1 : 0; }
        @Override public boolean isEnabled(int i) { return !(items.get(i) instanceof Header); }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            Object o = items.get(i);
            if (o instanceof Header) {
                Header h = (Header) o;
                TextView tv = convert instanceof TextView ? (TextView) convert : new TextView(getActivity());
                tv.setText(h.title + "  (" + h.count + ")");
                tv.setTextColor(getResources().getColor(R.color.accent));
                tv.setTextSize(15);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setPadding(dp(4), dp(12), dp(4), dp(4));
                return tv;
            }
            View v = convert != null ? convert : LayoutInflater.from(getActivity())
                    .inflate(R.layout.row_download, parent, false);
            DownloadStore.Item it = (DownloadStore.Item) o;


            TextView name = v.findViewById(R.id.txtName);
            TextView status = v.findViewById(R.id.txtStatus);
            ProgressBar bar = v.findViewById(R.id.progress);
            ImageButton action = v.findViewById(R.id.btnAction);

            name.setText(it.name);
            int pct = it.total > 0 ? (int) (it.downloaded * 100 / it.total) : 0;
            bar.setProgress(pct);
            bar.setIndeterminate(it.total <= 0 && DownloadStore.ST_RUNNING.equals(it.state));
            bar.setVisibility(DownloadStore.ST_DONE.equals(it.state) ? View.GONE : View.VISIBLE);

            StringBuilder sb = new StringBuilder();
            switch (it.state) {
                case DownloadStore.ST_RUNNING:
                    if (it.total > 0) sb.append(pct).append("%  ·  ");
                    if (it.speed > 0) sb.append(Util.formatSpeed(it.speed));
                    else sb.append(getString(R.string.state_running));
                    break;
                case DownloadStore.ST_PAUSED:
                    sb.append(getString(R.string.state_paused));
                    if (!it.resumable) sb.append(" · ").append(getString(R.string.no_resume));
                    break;
                case DownloadStore.ST_WAITING_WIFI:
                    sb.append(getString(R.string.state_paused)).append(" · ")
                            .append(getString(R.string.state_waiting_wifi));
                    break;
                case DownloadStore.ST_SCHEDULED:
                    sb.append(getString(R.string.state_scheduled,
                            Prefs.schedMinutes() < 0 ? "" : Scheduler.label(Prefs.schedMinutes())));
                    break;
                case DownloadStore.ST_DONE:
                    sb.append(getString(R.string.state_done)).append("  ·  ")
                            .append(Util.formatBytes(it.downloaded));
                    break;
                case DownloadStore.ST_ERROR:
                    if ("protected".equals(it.error)) sb.append(getString(R.string.state_protected));
                    else if ("torrents_unsupported".equals(it.error)) sb.append(getString(R.string.torrent_unsupported));
                    else if (it.error != null && it.error.startsWith("torrent")) sb.append(getString(R.string.torrent_failed));
                    else {
                        sb.append(getString(R.string.state_error));
                        String why = Util.httpCode(it.error);
                        if (why == null && Util.isNetworkError(it.error)) why = getString(R.string.err_network);
                        if (why == null && it.error != null && it.error.contains("mediastore")) why = getString(R.string.err_storage);
                        if (why != null) sb.append(" · ").append(why);
                    }
                    break;
                default:
                    sb.append(getString(R.string.state_running));
            }
            status.setText(sb);

            if (DownloadStore.ST_RUNNING.equals(it.state)) {
                action.setImageResource(R.drawable.ic_pause);
                action.setOnClickListener(x ->
                        DownloadService.action(getActivity(), DownloadService.ACTION_PAUSE, it.id));
            } else if (DownloadStore.ST_DONE.equals(it.state)) {
                action.setImageResource(R.drawable.ic_more);
                action.setOnClickListener(x -> showDoneMenu(it));
            } else {
                action.setImageResource(R.drawable.ic_play);
                action.setOnClickListener(x ->
                        DownloadService.action(getActivity(), DownloadService.ACTION_RESUME, it.id));
            }
            return v;
        }
    }
}
