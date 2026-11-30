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
    @Test public void mainLaunches() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        assertNotNull(a.findViewById(R.id.navBrowser));
    }
    @Test public void settingsLaunches() { Robolectric.buildActivity(SettingsActivity.class).setup(); }
    @Test public void aboutLaunches() { Robolectric.buildActivity(AboutActivity.class).setup(); }
    @Test public void historyLaunches() { Robolectric.buildActivity(HistoryActivity.class).setup(); }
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
}
