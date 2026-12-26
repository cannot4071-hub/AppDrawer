package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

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

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        AlertDialog dialog = new AlertDialog.Builder(this, DockSettings.dialogTheme())
                .setTitle("Keep background apps in check")
                .setMessage("App Drawer can set \"Background process limit\" for you after every "
                        + "restart.\n\n" + ProcessLimit.HOWTO)
                .setCancelable(false)
                .setPositiveButton("OK", null)
                .setNeutralButton("Copy command", null)
                .setNegativeButton("Use Shizuku", null)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) { finish(); }
        });
        dialog.show();
        /* set afterwards, so these two don't close the window by themselves */
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(
                        ClipData.newPlainText("command", "adb shell " + ProcessLimit.GRANT));
                toast("Copied");
            }
        });
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { useShizuku(); }
        });
    }

    private void toast(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show();
    }

    private void useShizuku() {
        if (rikka.shizuku.Shizuku.pingBinder() && !DockService.shizukuReady()) {
            rikka.shizuku.Shizuku.requestPermission(1);
            toast("Allow it, then press \"Use Shizuku\" again");
            return;
        }
        new Thread() {
            @Override public void run() {
                try { DockService.shell(ProcessLimit.GRANT); }      /* Shizuku, or root */
                catch (Exception e) { android.util.Log.w("AppDrawer", "grant", e); }
                runOnUiThread(new Runnable() {
                    public void run() {
                        boolean ok = ProcessLimit.granted(Welcome.this);
                        toast(ok ? "Done. You don't need Shizuku for this again."
                                : "It didn't work: is Shizuku/Shizako running?");
                        if (ok) {
                            ProcessLimit.apply(Welcome.this, null);
                            finish();
                        }
                    }
                });
            }
        }.start();
    }
}
