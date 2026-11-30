package com.bplus.downloader;
import android.content.Intent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.assertNotNull;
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
}
