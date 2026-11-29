package com.bplus.downloader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** History + bookmarks browser, two tabs sharing one list. */
public class HistoryActivity extends Activity {

    private boolean showingHistory = true;
    private EditText search;
    private ListView list;
    private TextView empty;
    private TextView tabHistory, tabBookmarks, clearAll;
    private final Adapter adapter = new Adapter();

    @Override
    protected void attachBaseContext(Context newBase) {
        Prefs.init(newBase);
        super.attachBaseContext(MainActivity.applyLanguage(newBase));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.init(this);
        setContentView(R.layout.activity_history);

        search = findViewById(R.id.searchBox);
        list = findViewById(R.id.list);
        empty = findViewById(R.id.emptyView);
        tabHistory = findViewById(R.id.tabHistory);
        tabBookmarks = findViewById(R.id.tabBookmarks);
        clearAll = findViewById(R.id.btnClearAll);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        tabHistory.setOnClickListener(v -> show(true));
        tabBookmarks.setOnClickListener(v -> show(false));
        clearAll.setOnClickListener(v -> {
            if (!showingHistory) return;
            new AlertDialog.Builder(this)
                    .setTitle(R.string.clear_all)
                    .setPositiveButton(R.string.clear_all, (d, w) -> {
                        DownloadStore.get(this).clearHistory();
                        reload();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        });

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b2, int c) {}
            public void onTextChanged(CharSequence s, int a, int b2, int c) { reload(); }
            public void afterTextChanged(Editable s) {}
        });

        list.setAdapter(adapter);
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            DownloadStore.Entry e = adapter.items.get(pos);
            new AlertDialog.Builder(this)
                    .setTitle(e.title == null || e.title.isEmpty() ? e.url : e.title)
                    .setItems(new String[]{getString(R.string.delete)}, (d, w) -> {
                        DownloadStore store = DownloadStore.get(this);
                        if (showingHistory) store.deleteHistory(e.url);
                        else store.removeBookmark(e.url);
                        reload();
                    })
                    .show();
            return true;
        });
        list.setOnItemClickListener((p, v, pos, id) -> {
            DownloadStore.Entry e = adapter.items.get(pos);
            android.content.Intent i = new android.content.Intent(this, MainActivity.class);
            i.setAction(android.content.Intent.ACTION_VIEW);
            i.setData(android.net.Uri.parse(e.url));
            startActivity(i);
        });

        show(true);
    }

    private void show(boolean history) {
        showingHistory = history;
        int active = 0xFFF0F2F5, idle = 0xFF969CA4;
        tabHistory.setTextColor(history ? active : idle);
        tabHistory.setBackgroundResource(history ? R.drawable.bg_tab_sel : R.drawable.bg_card_round);
        tabHistory.setTypeface(null, history ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        tabBookmarks.setTextColor(!history ? active : idle);
        tabBookmarks.setBackgroundResource(!history ? R.drawable.bg_tab_sel : R.drawable.bg_card_round);
        tabBookmarks.setTypeface(null, !history ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        clearAll.setVisibility(history ? View.VISIBLE : View.GONE);
        reload();
    }

    private void reload() {
        DownloadStore store = DownloadStore.get(this);
        String q = search.getText().toString();
        adapter.items = showingHistory ? store.listHistory(q) : store.listBookmarks(q);
        adapter.notifyDataSetChanged();
        empty.setText(showingHistory ? R.string.no_history : R.string.no_bookmarks);
        empty.setVisibility(adapter.items.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private class Adapter extends BaseAdapter {
        List<DownloadStore.Entry> items = new ArrayList<>();

        public int getCount() { return items.size(); }
        public Object getItem(int i) { return items.get(i); }
        public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            if (v == null) {
                v = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.row_history, parent, false);
            }
            DownloadStore.Entry e = items.get(i);
            ImageView icon = v.findViewById(R.id.icon);
            icon.setImageResource(showingHistory ? R.drawable.ic_clock : R.drawable.ic_star_fill);
            TextView title = v.findViewById(R.id.rowTitle);
            title.setText(e.title == null || e.title.isEmpty() ? e.url : e.title);
            ((TextView) v.findViewById(R.id.rowUrl)).setText(e.url);
            TextView time = v.findViewById(R.id.rowTime);
            time.setText(DateUtils.getRelativeTimeSpanString(e.at));
            time.setVisibility(showingHistory ? View.VISIBLE : View.GONE);

            ImageButton star = v.findViewById(R.id.btnStarRow);
            boolean bookmarked = DownloadStore.get(parent.getContext()).isBookmarked(e.url);
            star.setImageResource(bookmarked ? R.drawable.ic_star_fill : R.drawable.ic_star);
            star.setOnClickListener(x -> {
                DownloadStore store = DownloadStore.get(parent.getContext());
                if (store.isBookmarked(e.url)) {
                    store.removeBookmark(e.url);
                    Toast.makeText(parent.getContext(), R.string.bookmark_removed, Toast.LENGTH_SHORT).show();
                } else {
                    store.addBookmark(e.url, e.title);
                    Toast.makeText(parent.getContext(), R.string.bookmark_added, Toast.LENGTH_SHORT).show();
                }
                reload();
            });
            return v;
        }
    }
}
