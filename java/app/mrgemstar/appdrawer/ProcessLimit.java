package app.mrgemstar.appdrawer;

import android.content.*;
import android.content.pm.PackageManager;
import android.provider.Settings;
import java.io.*;

/**
 * Sets "Background process limit" after each restart. Needs SET_PROCESS_LIMIT, which is granted
 * once with "pm grant" and survives restarts. The Android call is hidden from apps, so it is made
 * by main() in a separate app_process runtime, which still runs as this app.
 */
public final class ProcessLimit {
    private static final String PERMISSION = "android.permission.SET_PROCESS_LIMIT";
    private static final String PM = "pm grant app.mrgemstar.appdrawer android.permission.";
    /* the limit; then two that let the dock list running apps without Shizuku */
    static final String GRANT = PM + "SET_PROCESS_LIMIT; " + PM + "DUMP; " + PM + "PACKAGE_USAGE_STATS";
    static final String COMMAND = "adb shell \"" + GRANT + "\"";
    static final String HOWTO = "Do this once (it survives restarts):\n\n"
            + "PC: turn on USB debugging, plug in the phone and run\n" + COMMAND + "\n\n"
            + "Or without a PC: start Shizuku/Shizako once and press \"Grant now\".";

    /** "get" prints the limit; a number sets it first. -1 is the standard limit. */
    public static void main(String[] args) {
        try {
            Object am;
            try {
                am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
            } catch (NoSuchMethodException old) {                     /* before Android 8 */
                am = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null);
            }
            Class<?> api = Class.forName("android.app.IActivityManager");
            if (!args[0].equals("get"))
                api.getMethod("setProcessLimit", int.class).invoke(am, Integer.parseInt(args[0]));
            System.out.println("limit=" + api.getMethod("getProcessLimit").invoke(am));
            System.exit(0);
        } catch (Throwable e) {
            System.out.println(e.getCause() != null ? e.getCause() : e);
            System.exit(1);
        }
    }

    static boolean granted(Context c) {
        return c.checkCallingOrSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    private static final String[] ALL = {PERMISSION, "android.permission.DUMP",
            "android.permission.PACKAGE_USAGE_STATS"};

    /** How many of the three "pm grant" permissions the app holds. */
    static int held(Context c) {
        int n = 0;
        for (String p : ALL)
            if (c.checkCallingOrSelfPermission(p) == PackageManager.PERMISSION_GRANTED) n++;
        return n;
    }

    static boolean allGranted(Context c) { return held(c) == ALL.length; }

    static final String REVOKE = GRANT.replace("pm grant", "pm revoke");

    /** Different after every restart. */
    static String boot(Context c) {
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"));
            try { return r.readLine(); } finally { r.close(); }
        } catch (IOException e) {
            return String.valueOf(Settings.Global.getInt(c.getContentResolver(), "boot_count", 0));
        }
    }

    static int chosen(Context c) {
        return c.getSharedPreferences("dock", Context.MODE_PRIVATE).getInt("bg_limit", 4);
    }

    /** Whether this limit (-1: the standard one) has been set since the last restart. */
    static boolean active(Context c, int limit) {
        return (boot(c) + ":" + limit).equals(
                c.getSharedPreferences("dock", Context.MODE_PRIVATE).getString("bg_done", ""));
    }

    /** True if the standard limit is wanted now: that switch is on and Shizuku answers. */
    static boolean standard(Context c) {
        return c.getSharedPreferences("dock", Context.MODE_PRIVATE).getBoolean("bg_shizuku", false)
                && DockService.shizukuReady();
    }

    /**
     * Sets the standard limit through Shizuku if wanted, otherwise the chosen one if switched on
     * and allowed. Tried once per restart. done may be null; it runs on the UI thread.
     */
    static void apply(Context context, final Runnable done) {
        final Context c = context.getApplicationContext();
        final SharedPreferences prefs = c.getSharedPreferences("dock", Context.MODE_PRIVATE);
        new Thread() {
            @Override public void run() {
                synchronized (ProcessLimit.class) {
                    boolean standard = standard(c);
                    int limit = standard ? -1 : chosen(c);
                    String mark = boot(c) + ":" + limit;
                    boolean wanted = standard || prefs.getBoolean("bg_auto", true) && granted(c);
                    if (wanted && !active(c, limit) && !mark.equals(prefs.getString("bg_tried", ""))) {
                        prefs.edit().putString("bg_tried", mark).apply();
                        if (set(c, limit, standard))        /* may change again later */
                            prefs.edit().putString("bg_done", mark).remove("bg_tried").apply();
                    }
                }
                if (done != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(done);
            }
        }.start();
    }

    /** Runs main() above: as the shell user through Shizuku, or else as this app. */
    private static boolean set(Context c, int limit, boolean shizuku) {
        Process p = null;
        try {
            if (shizuku) {
                DockService.shell("CLASSPATH='" + c.getPackageCodePath() + "' app_process /system/bin "
                        + ProcessLimit.class.getName() + " " + limit);
                return true;
            }
            ProcessBuilder run = new ProcessBuilder("/system/bin/app_process",
                    "/system/bin", ProcessLimit.class.getName(), String.valueOf(limit));
            run.environment().put("CLASSPATH", c.getPackageCodePath());
            run.redirectErrorStream(true);
            p = run.start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            for (String line; (line = r.readLine()) != null; )
                android.util.Log.i("AppDrawer", "process limit: " + line);
            r.close();
            return p.waitFor() == 0;
        } catch (Exception e) {
            android.util.Log.w("AppDrawer", "process limit", e);
            return false;
        } finally {
            if (p != null) p.destroy();      /* closes its pipes now */
        }
    }
}
