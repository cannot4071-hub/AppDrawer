package app.mrgemstar.appdrawer;

import android.app.AlertDialog;
import android.app.NativeActivity;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import java.util.*;

/**
 * The home screen's grid again, for the hidden apps. It has its own process, so the native code's
 * state is its own and settings are read afresh each time; both end when it leaves the screen.
 */
public final class Secret extends NativeActivity {
    private AlertDialog picker;

    /** The + tile; called from the native render thread. */
    public void pick() {
        runOnUiThread(new Runnable() {
            public void run() { choose(); }
        });
    }

    private void choose() {
        if (isFinishing() || picker != null && picker.isShowing()) return;
        final Map<String, String> names = new HashMap<String, String>();
        for (ResolveInfo app : getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0))
            if (!app.activityInfo.packageName.equals(getPackageName()))
                names.put(app.activityInfo.packageName, IconCache.label(this, app));
        final List<String> apps = new ArrayList<String>(names.keySet());
        Collections.sort(apps, new Comparator<String>() {
            public int compare(String a, String b) {
                return names.get(a).compareToIgnoreCase(names.get(b));
            }
        });
        final Set<String> hidden = Hidden.saved(this);
        CharSequence[] rows = new CharSequence[apps.size()];
        boolean[] ticked = new boolean[apps.size()];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = names.get(apps.get(i));
            ticked[i] = hidden.contains(apps.get(i));
        }
        picker = new AlertDialog.Builder(this, DockSettings.dialogTheme())
                .setTitle("Add apps")
                .setMultiChoiceItems(rows, ticked, new DialogInterface.OnMultiChoiceClickListener() {
                    public void onClick(DialogInterface d, int which, boolean on) {
                        if (on) hidden.add(apps.get(which));
                        else hidden.remove(apps.get(which));
                    }
                })
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        Hidden.save(Secret.this, hidden);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
        DockSettings.blacken(picker);
    }

    @Override protected void onStop() {
        super.onStop();
        if (picker != null) picker.dismiss();
        finish();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (isFinishing()) android.os.Process.killProcess(android.os.Process.myPid());
    }
}
