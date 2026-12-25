package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

/** "Smart Dock" icon: starts the dock, or opens its settings. */
public class DockSetup extends Activity {
    static boolean allowed(Context c) {
        /* before Android 6 the permission is granted at install */
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!allowed(this)) {
            say("Allow 'Display over other apps', then tap Smart Dock again");
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } else {
            boolean wasOn = DockService.on;
            startService(new Intent(this, DockService.class));
            if (wasOn || !DockService.shizukuReady())
                startActivity(new Intent(this, DockSettings.class));
            else say("Smart Dock is on");
        }
        finish();
    }

    private void say(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
