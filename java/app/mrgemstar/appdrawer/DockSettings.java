package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Drawer Settings: the app pinned to the Smart Dock, and the edge scroll space. */
public class DockSettings extends Activity {
    static String pinned(Context c) {
        return c.getSharedPreferences("dock", MODE_PRIVATE).getString("pin", null);
    }

    private LinearLayout page;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL);     /* starts at the top */
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(page);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        /* the overlay permission may just have been granted */
        if (DockSetup.allowed(this)) startService(new Intent(this, DockService.class));
        show();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(-1);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        return t;
    }

    private void show() {
        page.removeAllViews();
        page.addView(text("Smart Dock shortcut", 18));
        View tile = null;
        String pkg = pinned(this), name = "Tap + to choose an app";
        if (pkg != null) try {
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(Icons.raw(this, pkg, 96));
            name = getPackageManager().getApplicationLabel(
                    getPackageManager().getApplicationInfo(pkg, 0)).toString();
            tile = icon;
        } catch (PackageManager.NameNotFoundException gone) { /* uninstalled: show + */ }
        if (tile == null) tile = text("+", 48);
        tile.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { choose(); }
        });
        page.addView(tile, new LinearLayout.LayoutParams(dp(96), dp(96)));
        page.addView(text(name, 14));
        setup();
        edgeSettings();
    }

    /** The slider and keypad live in EdgeControls, which is only created while this is on. */
    private void edgeSettings() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        /* a plain label, and next to it the button: same classic theme as the slider */
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER);
        line.setPadding(0, dp(16), 0, 0);
        line.addView(text("Edge scroll space", 16));
        ToggleButton toggle = new ToggleButton(this);
        toggle.setTextOn("ON");
        toggle.setTextOff("OFF");
        toggle.setChecked(prefs.getBoolean("edge_on", true));
        toggle.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton v, boolean on) {
                prefs.edit().putBoolean("edge_on", on).apply();
                holder.removeAllViews();
                if (on) holder.addView(new EdgeControls(DockSettings.this));
            }
        });
        line.addView(toggle, new LinearLayout.LayoutParams(dp(80), -2));
        page.addView(line, new LinearLayout.LayoutParams(-1, -2));
        page.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        if (toggle.isChecked()) holder.addView(new EdgeControls(this));
    }

    private void button(String label, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(action);
        page.addView(b, new LinearLayout.LayoutParams(-2, -2));
    }

    private void setup() {
        if (!DockSetup.allowed(this))
            button("Allow 'Display over other apps'", new View.OnClickListener() {
                public void onClick(View v) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                }
            });
        if (rikka.shizuku.Shizuku.pingBinder() && !DockService.shizukuReady())
            button("Allow Shizuku", new View.OnClickListener() {
                public void onClick(View v) { rikka.shizuku.Shizuku.requestPermission(1); }
            });
    }

    static int dialogTheme() {
        return Build.VERSION.SDK_INT >= 22 ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : AlertDialog.THEME_DEVICE_DEFAULT_DARK;
    }

    private void choose() {
        final PackageManager pm = getPackageManager();
        final List<ResolveInfo> apps = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        Collections.sort(apps, new ResolveInfo.DisplayNameComparator(pm));
        for (int i = apps.size() - 1; i >= 0; i--)
            if (apps.get(i).activityInfo.packageName.equals(getPackageName())) apps.remove(i);
        CharSequence[] names = new CharSequence[apps.size() + 1];
        names[0] = "None";
        for (int i = 0; i < apps.size(); i++) names[i + 1] = apps.get(i).loadLabel(pm);
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Choose an app")
                .setItems(names, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        getSharedPreferences("dock", MODE_PRIVATE).edit().putString("pin",
                                which == 0 ? null : apps.get(which - 1).activityInfo.packageName).apply();
                        show();
                    }
                }).show();
    }
}
