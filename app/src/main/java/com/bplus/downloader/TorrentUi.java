package com.bplus.downloader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Dialogs and intents for torrents. The first torrent shows a plain warning once. */
public class TorrentUi {

    public static final int REQ_PICK = 51;

    static void confirm(Activity a, Runnable go) {
        if (Prefs.torrentAck()) { go.run(); return; }
        new AlertDialog.Builder(a)
                .setTitle(R.string.torrent_warn_title)
                .setMessage(R.string.torrent_warn_text)
                .setPositiveButton(R.string.torrent_warn_ok, (d, w) -> { Prefs.torrentAck(true); go.run(); })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    static void addMagnetNow(Activity a, String magnet) {
        int r = TorrentManager.addMagnet(a, magnet);
        Toast.makeText(a, r == 0 ? R.string.torrent_added : r == 2 ? R.string.torrent_dup : R.string.torrent_bad_magnet,
                Toast.LENGTH_SHORT).show();
    }

    static void addUri(Activity a, Uri uri) {
        confirm(a, () -> {
            int r = TorrentManager.addFile(a, uri);
            Toast.makeText(a, r == 0 ? R.string.torrent_added : R.string.bad_torrent, Toast.LENGTH_SHORT).show();
        });
    }

    /** Settings: paste a magnet link or choose a .torrent file. */
    public static void addDialog(Activity a) {
        final EditText et = new EditText(a);
        et.setHint("magnet:?xt=urn:btih:...");
        et.setSingleLine(false);
        et.setMaxLines(4);
        final TextView pick = new TextView(a);
        pick.setText(R.string.torrent_choose_file);
        pick.setTextColor(0xFF3F8CFF);
        pick.setTextSize(15);
        int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
        pick.setPadding(0, pad, 0, 0);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(et);
        box.addView(pick);
        final AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle(R.string.torrent_add)
                .setView(box)
                .setPositiveButton(R.string.torrent_add_btn, (d, w) -> {
                    final String m = et.getText().toString().trim();
                    confirm(a, () -> addMagnetNow(a, m));
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        pick.setOnClickListener(v -> {
            dlg.dismiss();
            try {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                a.startActivityForResult(i, REQ_PICK);
            } catch (Exception e) {
                Toast.makeText(a, R.string.bad_torrent, Toast.LENGTH_SHORT).show();
            }
        });
        dlg.show();
    }

    /** magnet: links and .torrent files opened from other apps. True when handled here. */
    public static boolean handleIntent(Activity a, Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return false;
        Uri d = intent.getData();
        if (d == null) return false;
        String scheme = d.getScheme() == null ? "" : d.getScheme().toLowerCase(java.util.Locale.US);
        if (scheme.equals("magnet")) {
            final String m = d.toString();
            confirm(a, () -> addMagnetNow(a, m));
            return true;
        }
        String type = intent.getType();
        if ((scheme.equals("content") || scheme.equals("file"))
                && ("application/x-bittorrent".equals(type)
                || (d.getPath() != null && d.getPath().toLowerCase(java.util.Locale.US).endsWith(".torrent")))) {
            addUri(a, d);
            return true;
        }
        return false;
    }
}
