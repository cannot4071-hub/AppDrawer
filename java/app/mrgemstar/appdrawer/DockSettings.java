package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Dock Settings: the app pinned to the Smart Dock, and the edge scroll space. */
public class DockSettings extends Activity {
    static String pinned(Context c) {
        return c.getSharedPreferences("dock", MODE_PRIVATE).getString("pin", null);
    }

    private LinearLayout page;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        useRenderer(this, "gpu_settings");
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
            name = IconCache.label(this, pkg, "", null);
            tile = icon;
        } catch (PackageManager.NameNotFoundException gone) { /* uninstalled: show + */ }
        if (tile == null) tile = text("+", 48);
        tile.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { choose(); }
        });
        page.addView(tile, new LinearLayout.LayoutParams(dp(96), dp(96)));
        page.addView(text(name, 14));
        setup();
        azSettings();
        onOff("Classic dock style", classic(this), new Switched() {
            public void to(boolean on) {
                getSharedPreferences("dock", MODE_PRIVATE).edit().putBoolean("classic", on).apply();
                if (DockSetup.allowed(DockSettings.this))      /* restyles the handle now */
                    startService(new Intent(DockSettings.this, DockService.class));
            }
        });
        handleSettings();
        hideSettings();
        edgeSettings();
        iconSettings();
        onOff("Unload off-screen icons",
                getSharedPreferences("dock", MODE_PRIVATE).getBoolean("unload", true), new Switched() {
                    public void to(boolean on) {
                        getSharedPreferences("dock", MODE_PRIVATE).edit().putBoolean("unload", on).apply();
                    }
                });
        fpsSettings();
        button("Rendering", new View.OnClickListener() {
            public void onClick(View v) { rendering(); }
        });
        onOff("Use wallpaper", getSharedPreferences("dock", MODE_PRIVATE).getBoolean("wallpaper", false),
                new Switched() {
                    public void to(boolean on) {
                        getSharedPreferences("dock", MODE_PRIVATE).edit().putBoolean("wallpaper", on).apply();
                    }
                });
        button("Color options", new View.OnClickListener() {
            public void onClick(View v) { colorOptions(); }
        });
        button("Debug options", new View.OnClickListener() {
            public void onClick(View v) { debugOptions(); }
        });
        button("Experimental features", new View.OnClickListener() {
            public void onClick(View v) { experimental(); }
        });
    }

    /** Bit depth or grayscale for the home screen; turning one on greys out the other. */
    private void colorOptions() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackgroundColor(0xff000000);
        LinearLayout main = page;               /* the helpers add to "page": lend them the menu */
        page = menu;

        /* 4, 8, 16, 32, and 64 where the screen can show more than ordinary colour */
        final int[] depths = maxDepth() == 64 ? new int[] {4, 8, 16, 32, 64}
                : new int[] {4, 8, 16, 32};
        int at = 2;                             /* 16 until chosen */
        for (int i = 0; i < depths.length; i++)
            if (depths[i] == prefs.getInt("depth", 16)) at = i;

        final Runnable[] look = new Runnable[1];
        final SeekBar depthSwitch = toggle("Variable bit color", prefs.getBoolean("depth_on", false),
                new Switched() {
                    public void to(boolean on) {
                        prefs.edit().putBoolean("depth_on", on).apply();
                        look[0].run();
                    }
                });
        final TextView value = text("Color depth: " + depths[at] + "-bit", 16);
        final SeekBar depth = new SeekBar(this);
        depth.setMax(depths.length - 1);
        depth.setProgress(at);
        depth.setPadding(dp(32), dp(12), dp(32), dp(12));
        depth.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                prefs.edit().putInt("depth", depths[progress]).apply();
                value.setText("Color depth: " + depths[progress] + "-bit");
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        page.addView(value);
        page.addView(depth, new LinearLayout.LayoutParams(-1, -2));
        final SeekBar graySwitch = toggle("Grayscale", prefs.getBoolean("gray_on", false),
                new Switched() {
                    public void to(boolean on) {
                        prefs.edit().putBoolean("gray_on", on).apply();
                        look[0].run();
                    }
                });
        TextView info = text("Variable bit color and Grayscale can't be used together: turning one "
                + "on disables the other.", 12);
        page.addView(info);
        page = main;

        look[0] = new Runnable() {
            public void run() {
                boolean bits = depthSwitch.getProgress() == 1, gray = graySwitch.getProgress() == 1;
                available((View) depthSwitch.getParent(), depthSwitch, !gray);
                available(value, value, bits && !gray);
                available(depth, depth, bits && !gray);
                available((View) graySwitch.getParent(), graySwitch, !bits);
            }
        };
        look[0].run();

        ScrollView scroll = new ScrollView(this);
        scroll.addView(menu);
        AlertDialog dialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Color options")
                .setView(scroll)
                .setPositiveButton("OK", null)
                .create();
        dialog.show();
        ((View) scroll.getParent()).setBackgroundColor(0xff000000);
    }

    /** Unavailable controls stay where they are, only darker. */
    private static void available(View whole, View control, boolean yes) {
        whole.setAlpha(yes ? 1f : 0.35f);
        control.setEnabled(yes);
    }

    /** 64-bit needs Android 9 and a wide-colour or HDR screen. */
    private int maxDepth() {
        if (Build.VERSION.SDK_INT < 28) return 32;
        Display display = getWindowManager().getDefaultDisplay();
        return display.isWideColorGamut() || display.isHdr() ? 64 : 32;
    }

    private void debugOptions() {
        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setGravity(Gravity.CENTER_HORIZONTAL);
        menu.setBackgroundColor(0xff000000);
        LinearLayout main = page;               /* the helpers add to "page": lend them the menu */
        page = menu;
        limitSettings();
        memorySettings();
        onOff("Restart message",
                getSharedPreferences("dock", MODE_PRIVATE).getBoolean("bootmsg", true), new Switched() {
                    public void to(boolean on) {
                        getSharedPreferences("dock", MODE_PRIVATE).edit().putBoolean("bootmsg", on).apply();
                    }
                });
        button("Preview restart message", new View.OnClickListener() {
            public void onClick(View v) { previewRestart(); }
        });
        page = main;
        ScrollView scroll = new ScrollView(this);
        scroll.addView(menu);
        AlertDialog dialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Debug options")
                .setView(scroll)
                .setPositiveButton("OK", null)
                .create();
        dialog.show();
        ((View) scroll.getParent()).setBackgroundColor(0xff000000);
    }

    /** The same message as after a restart, without waiting for one. */
    private void previewRestart() {
        final AlertDialog dialog = restartMessage(new AlertDialog.Builder(this,
                classic(this) ? dialogTheme() : android.R.style.Theme_DeviceDefault_Dialog_Alert));
        showRestartMessage(dialog, null, new Runnable() {
            public void run() {
                dialog.dismiss();
                developerOptions(DockSettings.this);
            }
        });
    }

    private static String restartText(Context c) {
        boolean granted = ProcessLimit.granted(c);
        String limit = !granted ? "Reminder: App Drawer can set \"Background process limit\" for "
                        + "you after every restart. " + ProcessLimit.HOWTO
                        + "\n\n(Dock Settings > Debug options has these buttons.)"
                : c.getSharedPreferences("dock", MODE_PRIVATE).getBoolean("bg_auto", true)
                        ? "App Drawer sets \"Background process limit\" to "
                                + ProcessLimit.chosen(c) + " for you."
                        : "Turn on Debug options > \"Auto-set process limit\" to have it set for you.";
        if (Build.VERSION.SDK_INT < 34) return "The device has restarted.\n\n" + limit;
        return "The device has restarted, if the Shizuku/Shizako service is not turned on, you "
                + "can't use the app drawer to close apps.\n\n" + limit;
    }

    static AlertDialog restartMessage(AlertDialog.Builder builder) {
        return builder.setMessage(restartText(builder.getContext()) + "\n\nPress OK 3 times to close.")
                .setCancelable(false)
                .setPositiveButton("OK", null)
                .setNegativeButton("Open Developer Options", null)
                .create();
    }

    /** Shows it. The listeners are set afterwards so that a press doesn't close it by itself. */
    static void showRestartMessage(final AlertDialog dialog, final Runnable closed,
            final Runnable developer) {
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            private int presses;
            public void onClick(View v) {
                if (++presses < 3) {
                    dialog.setMessage(restartText(dialog.getContext()) + "\n\nPress OK 3 times to close ("
                            + presses + " of 3).");
                    return;
                }
                dialog.dismiss();
                if (closed != null) closed.run();
            }
        });
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { developer.run(); }
        });
    }

    /** Developer Options, or "About phone" while they are still switched off. */
    static void developerOptions(Context c) {
        boolean on = Settings.Global.getInt(c.getContentResolver(),
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0;
        if (!on) Toast.makeText(c, "Developer Options are off. Tap \"Build number\" 7 times "
                + "to turn them on.", Toast.LENGTH_LONG).show();
        try {
            c.startActivity(new Intent(on ? Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
                    : Settings.ACTION_DEVICE_INFO_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException missing) {
            c.startActivity(new Intent(Settings.ACTION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    /* Handle size in pixels. Default width is the original 5dp; height runs from 80dp to 1.5x. */
    static int handleWidth(Context c) {
        int def = (int) (5 * c.getResources().getDisplayMetrics().density);
        int px = c.getSharedPreferences("dock", MODE_PRIVATE).getInt("handle_w", def);
        return Math.max(5, Math.min(90, px));
    }

    private static int minHeight(Context c) {
        return (int) (80 * c.getResources().getDisplayMetrics().density);
    }

    static int handleHeight(Context c) {
        int min = minHeight(c);
        int px = c.getSharedPreferences("dock", MODE_PRIVATE).getInt("handle_h", min);
        return Math.max(min, Math.min(min * 3 / 2, px));
    }

    private void handleSettings() {
        Runnable resize = new Runnable() {
            public void run() {
                if (DockSetup.allowed(DockSettings.this))
                    startService(new Intent(DockSettings.this, DockService.class));
            }
        };
        int min = minHeight(this);
        page.addView(text("Smart Dock handle width", 16));
        page.addView(new EdgeControls(this, "handle_w", 5, 90, handleWidth(this),
                getResources().getDisplayMetrics().widthPixels, resize),
                new LinearLayout.LayoutParams(-1, -2));
        page.addView(text("Smart Dock handle height", 16));
        page.addView(new EdgeControls(this, "handle_h", min, min * 3 / 2, handleHeight(this),
                getResources().getDisplayMetrics().heightPixels, resize),
                new LinearLayout.LayoutParams(-1, -2));
    }

    static boolean classic(Context c) {
        return c.getSharedPreferences("dock", MODE_PRIVATE).getBoolean("classic", true);
    }

    private interface Switched {
        void to(boolean on);
    }

    /** A red/green light that holds a slider still, so scrolling past can't change it. Remembered. */
    static View lock(final SeekBar bar, String name) {
        Context c = bar.getContext();
        final SharedPreferences prefs = c.getSharedPreferences("dock", MODE_PRIVATE);
        final String key = "lock_" + name;
        final LockLed led = new LockLed(c);
        final Runnable look = new Runnable() {
            public void run() {
                boolean locked = prefs.getBoolean(key, false);
                bar.setEnabled(!locked);
                led.show(locked);
            }
        };
        led.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                prefs.edit().putBoolean(key, !prefs.getBoolean(key, false)).apply();
                look.run();
            }
        });
        look.run();
        return led;
    }

    static int lockWidth(Context c) {
        return (int) (48 * c.getResources().getDisplayMetrics().density);
    }

    /** A full-width slider with its lock light at the right edge. */
    static LinearLayout lockable(SeekBar bar, String name) {
        Context c = bar.getContext();
        LinearLayout line = new LinearLayout(c);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(bar, new LinearLayout.LayoutParams(0, -2, 1f));
        line.addView(lock(bar, name), new LinearLayout.LayoutParams(lockWidth(c), -2));
        return line;
    }

    /** On/off as a two-position slider, coloured like the size slider, with its lock light. */
    private SeekBar onOff(String title, boolean on, Switched action) {
        SeekBar toggle = toggle(title, on, action);
        ((LinearLayout) toggle.getParent()).addView(lock(toggle, title),
                new LinearLayout.LayoutParams(lockWidth(this), -2));
        return toggle;
    }

    /** The same without a lock light. */
    private SeekBar toggle(String title, boolean on, final Switched action) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(16), 0, 0);
        TextView name = text(title, 16);
        name.setGravity(Gravity.LEFT);
        line.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));             /* may wrap */
        SeekBar toggle = new SeekBar(this);
        toggle.setMax(1);                                /* 0 is off, 1 is on */
        toggle.setProgress(on ? 1 : 0);
        toggle.setPadding(dp(16), dp(12), dp(16), dp(12));
        final TextView state = text(on ? "ON" : "OFF", 16);
        toggle.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                state.setText(progress == 1 ? "ON" : "OFF");
                action.to(progress == 1);
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        line.addView(toggle, new LinearLayout.LayoutParams(dp(96), -2));
        line.addView(state, new LinearLayout.LayoutParams(dp(56), -2));
        page.addView(line, new LinearLayout.LayoutParams(-1, -2));
        return toggle;
    }

    /** A-Z bar on/off, and its height. The launcher reads both when it comes back. */
    private void azSettings() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        final SeekBar toggle = onOff("A-Z bar", prefs.getBoolean("az_on", true), new Switched() {
            public void to(boolean on) {
                prefs.edit().putBoolean("az_on", on).apply();
                holder.removeAllViews();
                if (on) addAzHeight(holder);
            }
        });
        page.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        if (toggle.getProgress() == 1) addAzHeight(holder);
    }

    private void addAzHeight(LinearLayout holder) {
        int screen = getResources().getDisplayMetrics().heightPixels;
        holder.addView(text("A-Z bar height", 16));
        holder.addView(new EdgeControls(this, "az_h", Math.min(dp(208), screen), screen, screen,
                screen, null), new LinearLayout.LayoutParams(-1, -2));
    }

    /** The slider and keypad live in EdgeControls, which is only created while this is on. */
    private void edgeSettings() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        final SeekBar toggle = onOff("Edge scroll space", prefs.getBoolean("edge_on", true),
                new Switched() {
                    public void to(boolean on) {
                        prefs.edit().putBoolean("edge_on", on).apply();
                        holder.removeAllViews();
                        if (on) holder.addView(new EdgeControls(DockSettings.this));
                    }
                });
        page.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        if (toggle.getProgress() == 1) holder.addView(new EdgeControls(this));
    }

    /** Auto-hide the dock button. The home screen always keeps it. */
    private void hideSettings() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        final SeekBar toggle = onOff("Auto-hide dock button", prefs.getBoolean("autohide", false),
                new Switched() {
                    public void to(boolean on) {
                        prefs.edit().putBoolean("autohide", on).apply();
                        holder.removeAllViews();
                        if (on) addHideTime(holder);
                        applyDock();
                    }
                });
        page.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        if (toggle.getProgress() == 1) addHideTime(holder);
    }

    private void addHideTime(LinearLayout holder) {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        int ms = prefs.getInt("hide_ms", 2000);
        final TextView value = text("Hide after " + ms + " ms", 16);
        SeekBar bar = new SeekBar(this);
        bar.setMax(45);                                  /* 500 to 5000 ms, steps of 100 */
        bar.setProgress((ms - 500) / 100);
        bar.setPadding(dp(32), dp(12), dp(32), dp(12));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                int chosen = 500 + progress * 100;
                value.setText("Hide after " + chosen + " ms");
                prefs.edit().putInt("hide_ms", chosen).apply();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { applyDock(); }
        });
        holder.addView(value);
        holder.addView(lockable(bar, "hide_ms"), new LinearLayout.LayoutParams(-1, -2));
        tapSettings(holder);
    }

    /** Width of the tap area: always between the button's width + 1 and + 200 pixels. */
    static int tapWidth(Context c) {
        int min = handleWidth(c) + 1;
        int chosen = c.getSharedPreferences("dock", MODE_PRIVATE).getInt("tap_px", 80);
        return Math.max(min, Math.min(min + 199, chosen));
    }

    /** Lives inside the auto-hide section, so it only shows while auto-hide is on. */
    private void tapSettings(LinearLayout parent) {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        final SeekBar toggle = onOff("Tap right side to show", prefs.getBoolean("tapzone", false),
                new Switched() {
                    public void to(boolean on) {
                        prefs.edit().putBoolean("tapzone", on).apply();
                        holder.removeAllViews();
                        if (on) addTapWidth(holder);
                        applyDock();
                    }
                });
        View line = (View) toggle.getParent();           /* onOff() puts it on the page */
        page.removeView(line);
        parent.addView(line, new LinearLayout.LayoutParams(-1, -2));
        parent.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        if (toggle.getProgress() == 1) addTapWidth(holder);
    }

    private void addTapWidth(LinearLayout holder) {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final int min = handleWidth(this) + 1;
        final TextView value = text("Tap area: " + tapWidth(this) + " px", 16);
        SeekBar bar = new SeekBar(this);
        bar.setMax(199);
        bar.setProgress(tapWidth(this) - min);
        bar.setPadding(dp(32), dp(12), dp(32), dp(12));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                prefs.edit().putInt("tap_px", min + progress).apply();
                value.setText("Tap area: " + (min + progress) + " px");
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { applyDock(); }
        });
        holder.addView(value);
        holder.addView(lockable(bar, "tap_px"), new LinearLayout.LayoutParams(-1, -2));
    }

    private void applyDock() {
        if (DockSetup.allowed(this)) startService(new Intent(this, DockService.class));
    }

    /** The fastest refresh rate the screen offers. */
    private int maxRefresh() {
        Display display = getWindowManager().getDefaultDisplay();
        float best = display.getRefreshRate();
        if (Build.VERSION.SDK_INT >= 23)
            for (Display.Mode mode : display.getSupportedModes())
                best = Math.max(best, mode.getRefreshRate());
        return Math.max(5, Math.round(best));
    }

    /** Steps of 5 up to the screen's own rate, which is also the value until moved. */
    private void fpsSettings() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final int max = maxRefresh();
        int chosen = prefs.getInt("fps", -1);
        if (chosen <= 0) chosen = max;
        chosen = Math.max(5, Math.min(max, chosen));
        final TextView value = text("Home screen FPS: " + chosen, 16);
        SeekBar bar = new SeekBar(this);
        bar.setMax((max + 4) / 5 - 1);
        bar.setProgress((chosen + 4) / 5 - 1);
        bar.setPadding(dp(32), dp(12), dp(32), dp(12));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;                  /* follow the screen until really chosen */
                int fps = Math.min(max, (progress + 1) * 5);
                value.setText("Home screen FPS: " + fps);
                prefs.edit().putInt("fps", fps).apply();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        page.addView(value);
        page.addView(lockable(bar, "fps"), new LinearLayout.LayoutParams(-1, -2));
    }

    /** "Background process limit", set again by the app after each restart. */
    private void limitSettings() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        final SeekBar toggle = onOff("Auto-set process limit", prefs.getBoolean("bg_auto", true),
                new Switched() {
                    public void to(boolean on) {
                        /* switched on again: set it again */
                        prefs.edit().putBoolean("bg_auto", on).remove("bg_done").remove("bg_tried").apply();
                        holder.removeAllViews();
                        if (on) addLimit(holder);
                    }
                });
        page.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        if (toggle.getProgress() == 1) addLimit(holder);
        onOff("Standard limit while Shizuku is on", prefs.getBoolean("bg_shizuku", false),
                new Switched() {
                    public void to(boolean on) {
                        prefs.edit().putBoolean("bg_shizuku", on)
                                .remove("bg_done").remove("bg_tried").apply();
                        ProcessLimit.apply(DockSettings.this, null);
                    }
                });
        button("Grant now", new View.OnClickListener() {
            public void onClick(View v) { Welcome.grantNow(DockSettings.this); }
        });
        button("Remove permissions", new View.OnClickListener() {
            public void onClick(View v) { confirmRemove(); }
        });
    }

    /** A black window with white text, like the other menus. Call blackenDialog() once shown. */
    static AlertDialog.Builder darkDialog(Context c, String title, String message) {
        TextView t = new TextView(c);
        t.setId(android.R.id.text1);
        t.setText(message);
        t.setTextColor(-1);
        t.setTextSize(16);
        int side = (int) (16 * c.getResources().getDisplayMetrics().density);
        t.setPadding(side, side, side, side);
        ScrollView scroll = new ScrollView(c);
        scroll.setBackgroundColor(0xff000000);
        scroll.addView(t);
        return new AlertDialog.Builder(c, dialogTheme()).setTitle(title).setView(scroll);
    }

    static void blackenDialog(AlertDialog dialog) {
        View scroll = (View) dialog.findViewById(android.R.id.text1).getParent();
        ((View) scroll.getParent()).setBackgroundColor(0xff000000);
    }

    private static final int PRESSES = 10;

    /** Taking the permissions away needs ten presses. */
    private void confirmRemove() {
        if (ProcessLimit.held(this) == 0) {
            Toast.makeText(this, "There are no permissions to remove", Toast.LENGTH_SHORT).show();
            return;
        }
        final String warning = "Remove the process limit, DUMP and usage permissions?\n\nThe limit "
                + "goes back to standard, and you'd have to grant them again.\n\nPress Remove "
                + PRESSES + " times to confirm.";
        final AlertDialog dialog = darkDialog(this, "Remove permissions", warning)
                .setPositiveButton("Remove", null)
                .setNegativeButton("Cancel", null)
                .create();
        dialog.show();
        blackenDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            private int presses;
            public void onClick(View v) {
                if (++presses < PRESSES) {
                    ((TextView) dialog.findViewById(android.R.id.text1)).setText(
                            warning + "\n\n(" + presses + " of " + PRESSES + ")");
                    return;
                }
                dialog.dismiss();
                removePermissions();
            }
        });
    }

    /** Through Shizuku or root; an app can't give these up by itself. */
    private void removePermissions() {
        final Context c = getApplicationContext();
        final String command = "CLASSPATH='" + getPackageCodePath() + "' app_process /system/bin "
                + ProcessLimit.class.getName() + " -1; " + ProcessLimit.REVOKE;
        getSharedPreferences("dock", MODE_PRIVATE).edit()
                .remove("bg_done").remove("bg_tried").apply();
        new Thread() {
            @Override public void run() {
                try { DockService.shell(command); }     /* carries on even if we are restarted */
                catch (Exception e) { android.util.Log.w("AppDrawer", "revoke", e); }
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (ProcessLimit.held(c) == 0)
                            Toast.makeText(c, "Permissions removed", Toast.LENGTH_LONG).show();
                        else removeByPc();
                    }
                });
            }
        }.start();
    }

    private void removeByPc() {
        if (isFinishing()) return;
        final String command = "adb shell \"" + ProcessLimit.REVOKE + "\"";
        AlertDialog dialog = darkDialog(this, "Couldn't remove them", "Start Shizuku/Shizako and "
                + "try again, or run this on a PC:\n\n" + command)
                .setPositiveButton("OK", null)
                .setNeutralButton("Copy command", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(
                                ClipData.newPlainText("command", command));
                    }
                })
                .create();
        dialog.show();
        blackenDialog(dialog);
    }

    private void addLimit(LinearLayout holder) {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final TextView value = text("Background process limit: " + ProcessLimit.chosen(this), 16);
        final TextView state = text("", 12);
        final Runnable report = new Runnable() {
            public void run() {
                state.setText(ProcessLimit.standard(DockSettings.this)
                        && ProcessLimit.active(DockSettings.this, -1) ? "Standard limit: Shizuku is on"
                        : !ProcessLimit.granted(DockSettings.this) ? "Not allowed yet"
                        : ProcessLimit.active(DockSettings.this, ProcessLimit.chosen(DockSettings.this))
                        ? "Set since the last restart"
                        : "Not set yet");
            }
        };
        SeekBar bar = new SeekBar(this);
        bar.setMax(4);                                   /* 0 to 4, as in Developer Options */
        bar.setProgress(ProcessLimit.chosen(this));
        bar.setPadding(dp(32), dp(12), dp(32), dp(12));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                prefs.edit().putInt("bg_limit", progress).apply();
                value.setText("Background process limit: " + progress);
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { ProcessLimit.apply(DockSettings.this, report); }
        });
        holder.addView(value);
        holder.addView(lockable(bar, "bg_limit"), new LinearLayout.LayoutParams(-1, -2));
        holder.addView(state);
        report.run();
        ProcessLimit.apply(this, report);
    }

    /** Phone details and the (not yet wired up) ColorOS cleaner switch. */
    private void experimental() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        boolean has = true;
        try {
            getPackageManager().getPackageInfo("com.oplus.athena", 0);
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            has = false;
        }
        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackgroundColor(0xff000000);
        LinearLayout main = page;
        page = menu;
        text("Phone model: " + Build.MODEL
                + "\nPhone manufacturer: " + Build.MANUFACTURER
                + "\nHas com.oplus.athena: " + (has ? "Available" : "N/A"), 16);
        SeekBar athena = toggle("Clean with com.oplus.athena", has && prefs.getBoolean("athena_on", false),
                new Switched() {
                    public void to(boolean on) {
                        prefs.edit().putBoolean("athena_on", on).apply();
                    }
                });
        available((View) athena.getParent(), athena, has);
        button("Grant now", new View.OnClickListener() {
            public void onClick(View v) { athenaGrant(); }
        });
        View grant = page.getChildAt(page.getChildCount() - 1);
        available(grant, grant, has);
        text("Not wired up yet: cleaning works the normal way whether this is on or off.", 12);
        page = main;

        ScrollView scroll = new ScrollView(this);
        scroll.addView(menu);
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Experimental features")
                .setView(scroll)
                .setPositiveButton("OK", null)
                .show();
        ((View) scroll.getParent()).setBackgroundColor(0xff000000);
    }

    private static final String ATHENA_PERMISSION = "oplus.permission.OPLUS_COMPONENT_SAFE";
    private static final String ATHENA_GRANT =
            "pm grant app.mrgemstar.appdrawer " + ATHENA_PERMISSION;

    /** Works like the process limit's "Grant now": Shizuku first, then the grant itself. */
    private void athenaGrant() {
        final AlertDialog dialog = darkDialog(this, "Allow Athena cleaning",
                "App Drawer will try to get the permission com.oplus.athena asks for. ColorOS "
                        + "may refuse it.\n\nPC: turn on USB debugging, plug in the phone and run\n"
                        + "adb shell " + ATHENA_GRANT + "\n\nOr without a PC: start Shizuku/Shizako "
                        + "and press \"Grant now\".")
                .setPositiveButton("OK", null)
                .setNeutralButton("Copy command", null)
                .setNegativeButton("Grant now", null)
                .create();
        final Runnable grant = new Runnable() {
            public void run() {
                if (rikka.shizuku.Shizuku.pingBinder() && !DockService.shizukuReady()) {
                    rikka.shizuku.Shizuku.requestPermission(2);     /* carries on when answered */
                    return;
                }
                new Thread() {
                    @Override public void run() {
                        try { DockService.shell(ATHENA_GRANT); }     /* Shizuku, or root */
                        catch (Exception e) { android.util.Log.w("AppDrawer", "athena grant", e); }
                        runOnUiThread(new Runnable() {
                            public void run() {
                                boolean ok = checkSelfPermission(ATHENA_PERMISSION)
                                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
                                say(ok ? "Athena permission granted" : "Couldn't grant: Shizuku/Shizako "
                                        + "isn't running, or ColorOS refused");
                                if (ok) dialog.dismiss();
                            }
                        });
                    }
                }.start();
            }
        };
        final rikka.shizuku.Shizuku.OnRequestPermissionResultListener answered =
                new rikka.shizuku.Shizuku.OnRequestPermissionResultListener() {
                    public void onRequestPermissionResult(int code, int result) {
                        if (code == 2 && result == android.content.pm.PackageManager.PERMISSION_GRANTED)
                            runOnUiThread(grant);
                    }
                };
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(answered);
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            public void onDismiss(android.content.DialogInterface d) {
                rikka.shizuku.Shizuku.removeRequestPermissionResultListener(answered);
            }
        });
        dialog.show();
        blackenDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                        .setPrimaryClip(android.content.ClipData.newPlainText("command",
                                "adb shell " + ATHENA_GRANT));
                say("Copied");
            }
        });
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { grant.run(); }
        });
    }

    private void say(String words) {
        android.widget.Toast.makeText(this, words, android.widget.Toast.LENGTH_LONG).show();
    }

    /** Off by default; the interval slider only exists while it is on. */
    private void memorySettings() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        final Runnable slider = new Runnable() {       /* one interval for both readouts */
            public void run() {
                holder.removeAllViews();
                if (prefs.getBoolean("mem_on", false) || prefs.getBoolean("fps_on", false))
                    addMemoryInterval(holder);
            }
        };
        final SeekBar memory = onOff("DRAM usage counter", prefs.getBoolean("mem_on", false),
                new Switched() {
                    public void to(boolean on) {
                        prefs.edit().putBoolean("mem_on", on).apply();
                        slider.run();
                        applyDock();
                    }
                });
        final SeekBar fps = onOff("FPS counter", prefs.getBoolean("fps_on", false),
                new Switched() {
                    public void to(boolean on) {
                        prefs.edit().putBoolean("fps_on", on).apply();
                        slider.run();
                        applyDock();
                    }
                });
        page.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        slider.run();
    }

    private void addMemoryInterval(LinearLayout holder) {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        int ms = prefs.getInt("mem_ms", 1000);
        final TextView value = text("Update every " + ms + " ms", 16);
        SeekBar bar = new SeekBar(this);
        bar.setMax(36);                                  /* 200 to 2000 ms, steps of 50 */
        bar.setProgress((ms - 200) / 50);
        bar.setPadding(dp(32), dp(12), dp(32), dp(12));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                int chosen = 200 + progress * 50;
                value.setText("Update every " + chosen + " ms");
                prefs.edit().putInt("mem_ms", chosen).apply();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { applyDock(); }
        });
        holder.addView(value);
        holder.addView(lockable(bar, "mem_ms"), new LinearLayout.LayoutParams(-1, -2));
    }

    /** The editor is only reachable while icon styling is on. */
    private void iconSettings() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final Button edit = new Button(this);
        edit.setText("Edit shapes and zoom");
        edit.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(DockSettings.this, IconStudio.class));
            }
        });
        boolean on = prefs.getBoolean("icons_on", false);
        edit.setVisibility(on ? View.VISIBLE : View.GONE);
        onOff("Icon shapes and zoom", on, new Switched() {
            public void to(boolean on) {
                prefs.edit().putBoolean("icons_on", on).apply();
                IconStyle.changed(DockSettings.this);       /* redraw with or without it */
                edit.setVisibility(on ? View.VISIBLE : View.GONE);
            }
        });
        page.addView(edit, new LinearLayout.LayoutParams(-2, -2));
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

    /** The classic pre-Android 3 dialog, to go with the sliders. */
    @SuppressWarnings("deprecation")
    static int dialogTheme() {
        return AlertDialog.THEME_TRADITIONAL;
    }

    private void choose() {
        final PackageManager pm = getPackageManager();
        final List<ResolveInfo> apps = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        final Map<ResolveInfo, String> labels = new HashMap<ResolveInfo, String>();
        for (ResolveInfo app : apps) labels.put(app, IconCache.label(this, app));
        Collections.sort(apps, new Comparator<ResolveInfo>() {
            public int compare(ResolveInfo a, ResolveInfo b) {
                return labels.get(a).compareToIgnoreCase(labels.get(b));
            }
        });
        for (int i = apps.size() - 1; i >= 0; i--)
            if (apps.get(i).activityInfo.packageName.equals(getPackageName())) apps.remove(i);
        CharSequence[] names = new CharSequence[apps.size() + 1];
        names[0] = "None";
        for (int i = 0; i < apps.size(); i++) names[i + 1] = labels.get(apps.get(i));
        final AlertDialog.Builder dialog = new AlertDialog.Builder(this, dialogTheme());
        final Map<Integer, Drawable> icons = new HashMap<Integer, Drawable>();  /* dies with the list */
        ListAdapter rows = new ArrayAdapter<CharSequence>(dialog.getContext(),
                android.R.layout.select_dialog_item, android.R.id.text1, names) {
            @Override public View getView(int position, View reuse, ViewGroup parent) {
                TextView row = (TextView) super.getView(position, reuse, parent);
                Drawable icon = icons.get(position);
                if (icon == null) {             /* only rows that come on screen are loaded */
                    if (position > 0) try {
                        icon = Icons.raw(DockSettings.this,
                                apps.get(position - 1).activityInfo.packageName, 40);
                    } catch (PackageManager.NameNotFoundException gone) { /* blank below */ }
                    if (icon == null) icon = new ColorDrawable(0);      /* keeps "None" aligned */
                    icons.put(position, icon);
                }
                icon.setBounds(0, 0, dp(40), dp(40));
                row.setCompoundDrawables(icon, null, null, null);
                row.setCompoundDrawablePadding(dp(12));
                row.setTextColor(0xffffffff);
                return row;
            }
        };
        AlertDialog shown = dialog.setTitle("Choose an app")
                .setAdapter(rows, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        getSharedPreferences("dock", MODE_PRIVATE).edit().putString("pin",
                                which == 0 ? null : apps.get(which - 1).activityInfo.packageName).apply();
                        show();
                    }
                }).show();
        blacken(shown);
        shown.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) { System.gc(); }   /* the icons' APKs */
        });
    }

    /** White rows on black, including the frame around the list. For every list dialog. */
    static void blacken(AlertDialog dialog) {
        ListView list = dialog.getListView();
        list.setBackgroundColor(0xff000000);
        list.setCacheColorHint(0xff000000);
        ((View) list.getParent()).setBackgroundColor(0xff000000);
    }

    /* CPU drawing unless switched to GPU under Rendering (the manifest turns the GPU off). */
    static boolean gpu(Context c, String what) {
        return c.getSharedPreferences("dock", MODE_PRIVATE).getBoolean(what, false);
    }

    /** For an activity's own window; must run before it has content. */
    static void useRenderer(Activity a, String what) {
        if (gpu(a, what))
            a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);
    }

    private void rendering() {
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final boolean own = gpu(this, "gpu_settings");
        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackgroundColor(0xff000000);
        String[] names = {"Smart Dock", "Dock Settings", "Icon Editor", "DRAM counter"};
        final String[] keys = {"gpu_dock", "gpu_settings", "gpu_icons", "gpu_counter"};
        for (int i = 0; i < names.length; i++) {
            final String key = keys[i];
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = text(names[i], 16);
            name.setGravity(Gravity.LEFT);
            line.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            SeekBar toggle = new SeekBar(this);
            toggle.setMax(1);                            /* left CPU, right GPU */
            toggle.setProgress(gpu(this, key) ? 1 : 0);
            toggle.setPadding(dp(16), dp(12), dp(16), dp(12));
            final TextView state = text(gpu(this, key) ? "GPU" : "CPU", 16);
            toggle.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                    state.setText(progress == 1 ? "GPU" : "CPU");
                    prefs.edit().putBoolean(key, progress == 1).apply();
                    applyDock();                         /* the dock and counter switch at once */
                }
                public void onStartTrackingTouch(SeekBar s) { }
                public void onStopTrackingTouch(SeekBar s) { }
            });
            line.addView(toggle, new LinearLayout.LayoutParams(dp(80), -2));
            line.addView(state, new LinearLayout.LayoutParams(dp(64), -2));
            line.addView(lock(toggle, key), new LinearLayout.LayoutParams(lockWidth(this), -2));
            menu.addView(line, new LinearLayout.LayoutParams(-1, -2));
        }
        menu.addView(text("GPU uses more memory. After switching back to CPU, force stop "
                + "App Drawer to get that memory back.", 12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(menu);
        AlertDialog dialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Rendering")
                .setView(scroll)
                .setPositiveButton("OK", null)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) {
                /* this screen needs a new window to change renderer */
                if (gpu(DockSettings.this, "gpu_settings") != own) recreate();
            }
        });
        dialog.show();
        ((View) scroll.getParent()).setBackgroundColor(0xff000000);
    }
}
