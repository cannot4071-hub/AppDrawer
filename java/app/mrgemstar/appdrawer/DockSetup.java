package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.Toast;
import rikka.shizuku.Shizuku;

/** "Smart Dock" icon: asks for one missing permission per tap, then starts the dock. */
public class DockSetup extends Activity {
    static boolean allowed(Context c) {
        return Settings.canDrawOverlays(c);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!Settings.canDrawOverlays(this)) {
            say("Allow 'Display over other apps', then tap Smart Dock again");
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } else {
            final boolean wasOn = DockService.on;
            startService(new Intent(this, DockService.class));
            /* Shizuku's connection arrives shortly after the app starts */
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                public void run() {
                    if (Shizuku.pingBinder() && !DockService.shizukuReady()) Shizuku.requestPermission(1);
                    else if (!Shizuku.pingBinder() && !DockService.usageAllowed(DockSetup.this)
                            && !(wasOn && getSharedPreferences("dock", MODE_PRIVATE).getBoolean("asked", false))) {
                        getSharedPreferences("dock", MODE_PRIVATE).edit().putBoolean("asked", true).apply();
                        say("No Shizuku? Allow Usage access for App Drawer");
                        startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                    } else if (wasOn) startActivity(new Intent(DockSetup.this, DockSettings.class));
                    else say("Smart Dock is on. It appears when apps are in the background");
                    finish();
                }
            }, 700);
            return;
        }
        finish();
    }

    private void say(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
