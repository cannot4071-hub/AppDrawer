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
    static final String GRANT = "pm grant app.mrgemstar.appdrawer " + PERMISSION;
    static final String HOWTO = "Do this once (it survives restarts):\n\n"
            + "PC: turn on USB debugging, plug in the phone and run\nadb shell " + GRANT + "\n\n"
            + "Or without a PC: start Shizuku/Shizako once and press \"Use Shizuku\".";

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

    /** Whether the chosen limit has been set since the last restart. */
    static boolean active(Context c) {
        return (boot(c) + ":" + chosen(c)).equals(
                c.getSharedPreferences("dock", Context.MODE_PRIVATE).getString("bg_done", ""));
    }

    /** Sets it if switched on, allowed and not done yet. done may be null; it runs on the UI thread. */
    static void apply(Context context, final Runnable done) {
        final Context c = context.getApplicationContext();
        final SharedPreferences prefs = c.getSharedPreferences("dock", Context.MODE_PRIVATE);
        new Thread() {
            @Override public void run() {
                synchronized (ProcessLimit.class) {
                    if (prefs.getBoolean("bg_auto", true) && granted(c) && !active(c)) {
                        int limit = chosen(c);
                        try {
                            ProcessBuilder run = new ProcessBuilder("/system/bin/app_process",
                                    "/system/bin", ProcessLimit.class.getName(), String.valueOf(limit));
                            run.environment().put("CLASSPATH", c.getPackageCodePath());
                            run.redirectErrorStream(true);
                            Process p = run.start();
                            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
                            for (String line; (line = r.readLine()) != null; )
                                android.util.Log.i("AppDrawer", "process limit: " + line);
                            r.close();
                            if (p.waitFor() == 0)
                                prefs.edit().putString("bg_done", boot(c) + ":" + limit).apply();
                        } catch (Exception e) {
                            android.util.Log.w("AppDrawer", "process limit", e);
                        }
                    }
                }
                if (done != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(done);
            }
        }.start();
    }
}
