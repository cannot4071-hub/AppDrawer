package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;

/** "Dock Settings" icon: starts the Smart Dock if it may, and opens the settings. */
public class DockSetup extends Activity {
    static boolean allowed(Context c) {
        /* before Android 6 the permission is granted at install */
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (allowed(this)) startService(new Intent(this, DockService.class));
        startActivity(new Intent(this, DockSettings.class));
        Welcome.firstLaunch(this);                  /* on top of the settings */
        finish();
    }
}
