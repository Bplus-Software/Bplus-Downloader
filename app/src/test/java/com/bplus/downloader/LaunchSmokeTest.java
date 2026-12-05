package com.bplus.downloader;
import android.content.Intent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class LaunchSmokeTest {
    static void overlay(OverlayPage p) {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        a.openOverlay(p);
        a.getFragmentManager().executePendingTransactions();
        org.junit.Assert.assertNotNull(p.getView());
    }
    @Test public void mainLaunches() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        assertNotNull(a.findViewById(R.id.navBrowser));
    }
    @Test public void settingsLaunches() { overlay(new SettingsActivity()); }
    @Test public void aboutLaunches() { overlay(new AboutActivity()); }
    @Test public void historyLaunches() { overlay(new HistoryActivity()); }
    @Test public void shieldDialogOpensAndBlockerInstalls() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        android.app.Fragment f = a.getFragmentManager().findFragmentByTag("browser");
        assertNotNull(f);
        java.lang.reflect.Field tf = f.getClass().getDeclaredField("tabs");
        tf.setAccessible(true);
        java.util.List<?> tabs = (java.util.List<?>) tf.get(f);
        assertFalse(tabs.isEmpty());
        Object tab = tabs.get(0);
        java.lang.reflect.Field hf = tab.getClass().getDeclaredField("host");
        hf.setAccessible(true);
        hf.set(tab, "m.youtube.com");
        java.lang.reflect.Method m = f.getClass().getDeclaredMethod("showSiteDialog", tab.getClass(), String.class);
        m.setAccessible(true);
        m.invoke(f, tab, "{\"trap\":\"on\",\"stripped\":1,\"fetchStripped\":2,\"docStart\":true,\"rules\":1}");
        hf.set(tab, "example.com");
        m.invoke(f, tab, null);
    }
    @Test public void overlayBackKeepsBrowserAndPops() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        android.app.Fragment br = a.getFragmentManager().findFragmentByTag("browser");
        a.openOverlay(new SettingsActivity());
        a.getFragmentManager().executePendingTransactions();
        assertEquals(1, a.getFragmentManager().getBackStackEntryCount());
        assertTrue(br.isVisible());           // browser never hidden under Settings
        a.openOverlay(new HistoryActivity());
        a.getFragmentManager().executePendingTransactions();
        a.onBackPressed();
        a.getFragmentManager().executePendingTransactions();
        assertEquals(1, a.getFragmentManager().getBackStackEntryCount());
        a.onBackPressed();
        a.getFragmentManager().executePendingTransactions();
        assertEquals(0, a.getFragmentManager().getBackStackEntryCount());
        assertTrue(br.isVisible());
    }
    @Test public void downloadsTabKeepsBrowserVisible() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        android.app.Fragment br = a.getFragmentManager().findFragmentByTag("browser");
        android.app.Fragment dl = a.getFragmentManager().findFragmentByTag("downloads");
        a.findViewById(R.id.navDownloads).performClick();
        a.getFragmentManager().executePendingTransactions();
        assertTrue(dl.isVisible());
        assertTrue(br.isVisible());
        a.findViewById(R.id.navBrowser).performClick();
        a.getFragmentManager().executePendingTransactions();
        assertFalse(dl.isVisible());
    }
    @Test public void fullscreenVideoShowsAndBackExits() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        final boolean[] hidden = {false};
        a.showCustomView(new android.view.View(a), () -> hidden[0] = true);
        assertTrue(a.isFullscreenVideo());
        a.onBackPressed();
        assertFalse(a.isFullscreenVideo());
        assertTrue(hidden[0]);
    }
}
