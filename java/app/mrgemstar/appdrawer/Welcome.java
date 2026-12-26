package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.view.View;
import android.widget.Toast;
import rikka.shizuku.Shizuku;

/** How to allow auto-setting the process limit: on the very first launch, and as a reminder. */
public class Welcome extends Activity {
    static void show(Context c) {
        c.startActivity(new Intent(c, Welcome.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** Only on the first launch of a fresh install: not after updates, restarts or force stops. */
    static void firstLaunch(Context c) {
        SharedPreferences prefs = c.getSharedPreferences("dock", MODE_PRIVATE);
        if (prefs.getBoolean("welcomed", false)) return;
        SharedPreferences.Editor edit = prefs.edit().putBoolean("welcomed", true);
        try {
            PackageInfo info = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (info.firstInstallTime == info.lastUpdateTime) {
                edit.putString("noticed_boot", ProcessLimit.boot(c));   /* nothing restarted yet */
                if (!ProcessLimit.granted(c)) show(c);
            }
        } catch (PackageManager.NameNotFoundException impossible) { /* it is us */ }
        edit.apply();
    }

    private final Handler ui = new Handler();
    private boolean closing;

    /* notices a grant made from a PC, too */
    private final Runnable watch = new Runnable() {
        public void run() {
            if (ProcessLimit.allGranted(Welcome.this)) done();
            else ui.postDelayed(this, 1000);
        }
    };

    private final Shizuku.OnRequestPermissionResultListener answered =
            new Shizuku.OnRequestPermissionResultListener() {
                public void onRequestPermissionResult(int code, int result) {
                    if (result == PackageManager.PERMISSION_GRANTED) grant();
                }
            };

    /** Opens the window and grants straight away. */
    static void grantNow(Context c) {
        c.startActivity(new Intent(c, Welcome.class).putExtra("now", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Shizuku.addRequestPermissionResultListener(answered);
        boolean debugging = Settings.Global.getInt(getContentResolver(),
                Settings.Global.ADB_ENABLED, 0) != 0;
        AlertDialog dialog = DockSettings.darkDialog(this, "Keep background apps in check",
                "App Drawer can set \"Background process limit\" for you after every restart, and "
                        + "list running apps without Shizuku.\n\n" + ProcessLimit.HOWTO
                        + (debugging ? "\n\nUSB debugging is on. Run the command on the PC and this "
                                + "window closes by itself." : ""))
                .setCancelable(false)
                .setPositiveButton("OK", null)
                .setNeutralButton("Copy command", null)
                .setNegativeButton("Grant now", null)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) { finish(); }
        });
        dialog.show();
        DockSettings.blackenDialog(dialog);
        /* set afterwards, so these two don't close the window by themselves */
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(
                        ClipData.newPlainText("command", ProcessLimit.COMMAND));
                toast("Copied");
            }
        });
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { grant(); }
        });
        if (getIntent().getBooleanExtra("now", false) && !ProcessLimit.allGranted(this)) grant();
    }

    @Override protected void onResume() {
        super.onResume();
        ui.post(watch);
    }

    @Override protected void onPause() {
        super.onPause();
        ui.removeCallbacks(watch);
    }

    @Override protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(answered);
        super.onDestroy();
    }

    private void toast(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show();
    }

    private void done() {
        if (closing) return;
        closing = true;
        toast("All permissions granted");
        ProcessLimit.apply(this, null);
        finish();
    }

    private void grant() {
        if (Shizuku.pingBinder() && !DockService.shizukuReady()) {
            Shizuku.requestPermission(1);                   /* carries on when answered */
            return;
        }
        new Thread() {
            @Override public void run() {
                try { DockService.shell(ProcessLimit.GRANT); }      /* Shizuku, or root */
                catch (Exception e) { android.util.Log.w("AppDrawer", "grant", e); }
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (ProcessLimit.allGranted(Welcome.this)) done();
                        else toast("Couldn't grant: start Shizuku/Shizako, or use the command on a PC");
                    }
                });
            }
        }.start();
    }
}
