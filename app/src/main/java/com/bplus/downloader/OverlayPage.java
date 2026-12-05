package com.bplus.downloader;

import android.app.Activity;
import android.app.Fragment;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * A full-screen page (Settings, History, About) shown on top of the browser inside
 * MainActivity. The browser underneath is never stopped, so the page keeps playing.
 */
public abstract class OverlayPage extends Fragment {

    private View content;

    /** Build the page. Subclasses return their root view. */
    protected abstract View createContent(LayoutInflater inflater, ViewGroup container);

    @Override
    public final View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle b) {
        Prefs.init(getActivity());
        content = createContent(inflater, container);
        FrameLayout wrap = new FrameLayout(getActivity());
        wrap.setBackgroundColor(0xFF0F1424);
        wrap.setClickable(true); // swallow touches so the page underneath never gets them
        wrap.addView(content, new FrameLayout.LayoutParams(-1, -1));
        return wrap;
    }

    protected Activity act() { return getActivity(); }

    protected <T extends View> T findViewById(int id) { return content.findViewById(id); }

    protected void finish() {
        Activity a = getActivity();
        if (a instanceof MainActivity) ((MainActivity) a).closeOverlay(this);
    }

    protected void runOnUiThread(Runnable r) {
        Activity a = getActivity();
        if (a != null) a.runOnUiThread(r);
    }
}
