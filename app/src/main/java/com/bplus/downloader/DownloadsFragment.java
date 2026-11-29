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

import java.util.ArrayList;
import java.util.List;

public class DownloadsFragment extends Fragment implements DownloadService.Listener {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ListView list;
    private TextView empty, speedBar, tabActive, tabFinished;
    private boolean showFinished = false;
    private final Adapter adapter = new Adapter();
    private DownloadStore store;

    @Override
    public View onCreateView(LayoutInflater inf, ViewGroup c, Bundle b) {
        View v = inf.inflate(R.layout.fragment_downloads, c, false);
        store = DownloadStore.get(getActivity());
        list = v.findViewById(R.id.listDownloads);
        empty = v.findViewById(R.id.emptyView);
        speedBar = v.findViewById(R.id.speedBar);
        tabActive = v.findViewById(R.id.tabActive);
        tabFinished = v.findViewById(R.id.tabFinished);

        list.setAdapter(adapter);
        tabActive.setOnClickListener(x -> selectTab(false));
        tabFinished.setOnClickListener(x -> selectTab(true));
        selectTab(false);

        v.findViewById(R.id.btnSettings).setOnClickListener(x ->
                startActivity(new Intent(getActivity(), SettingsActivity.class)));

        list.setOnItemLongClickListener((parent, view, pos, id) -> {
            DownloadStore.Item it = adapter.items.get(pos);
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
        int sel = 0xFF2F7DFF, idleBg = 0x00000000;
        tabActive.setBackgroundResource(finished ? 0 : R.drawable.bg_tab_sel);
        tabFinished.setBackgroundResource(finished ? R.drawable.bg_tab_sel : 0);
        tabActive.setTextColor(finished ? 0xFF969CA4 : 0xFFFFFFFF);
        tabFinished.setTextColor(finished ? 0xFFFFFFFF : 0xFF969CA4);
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
        adapter.items = filtered;
        adapter.notifyDataSetChanged();
        empty.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
        if (anyRunning && !showFinished) {
            speedBar.setText(getString(R.string.total_speed) + " " + Util.formatSpeed(totalSpeed));
            speedBar.setVisibility(View.VISIBLE);
        } else {
            speedBar.setVisibility(View.GONE);
        }
    }

    private class Adapter extends BaseAdapter {
        List<DownloadStore.Item> items = new ArrayList<>();

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            View v = convert != null ? convert : LayoutInflater.from(getActivity())
                    .inflate(R.layout.row_download, parent, false);
            DownloadStore.Item it = items.get(i);

            TextView name = v.findViewById(R.id.txtName);
            TextView status = v.findViewById(R.id.txtStatus);
            ProgressBar bar = v.findViewById(R.id.progress);
            ImageButton action = v.findViewById(R.id.btnAction);

            name.setText(it.name);
            int pct = it.total > 0 ? (int) (it.downloaded * 100 / it.total) : 0;
            bar.setProgress(pct);
            bar.setIndeterminate(it.total <= 0 && DownloadStore.ST_RUNNING.equals(it.state));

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
                case DownloadStore.ST_DONE:
                    sb.append(getString(R.string.state_done)).append("  ·  ")
                            .append(Util.formatBytes(it.downloaded));
                    break;
                case DownloadStore.ST_ERROR:
                    if ("protected".equals(it.error)) sb.append(getString(R.string.state_protected));
                    else sb.append(getString(R.string.state_error));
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
                action.setImageResource(R.drawable.ic_check);
                action.setOnClickListener(null);
            } else {
                action.setImageResource(R.drawable.ic_play);
                action.setOnClickListener(x ->
                        DownloadService.action(getActivity(), DownloadService.ACTION_RESUME, it.id));
            }
            return v;
        }
    }
}
