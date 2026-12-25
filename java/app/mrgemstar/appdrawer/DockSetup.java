package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.Toast;

/** "Smart Dock" icon: asks for one missing permission per tap, then starts the dock. */
public class DockSetup extends Activity {
    static boolean allowed(Context c) {
        AppOpsManager ops = (AppOpsManager) c.getSystemService(APP_OPS_SERVICE);
        return Settings.canDrawOverlays(c) && ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), c.getPackageName()) == AppOpsManager.MODE_ALLOWED;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!Settings.canDrawOverlays(this)) {
            say("Allow 'Display over other apps', then tap Smart Dock again");
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } else if (!allowed(this)) {
            say("Allow Usage access for App Drawer, then tap Smart Dock again");
            startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
        } else {
            startService(new Intent(this, DockService.class));
            say("Smart Dock is on: swipe the handle on the right edge");
        }
        finish();
    }

    private void say(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
