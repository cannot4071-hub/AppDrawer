package app.mrgemstar.appdrawer;

import android.content.Context;
import android.content.pm.*;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.os.Build;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * Names and finished icons of other apps, saved once. Reading them from an app's own APK keeps
 * that APK mapped into our memory, so it is only done again when something has changed.
 */
public final class IconCache {
    private static volatile boolean opened;          /* an APK was opened for a name since last asked */
    private static byte[] pixels;           /* the dock's; reused, guarded by the class lock */

    /** Changes with the app's version, a system update or the language. */
    private static String stamp(Context c, String pkg) throws PackageManager.NameNotFoundException {
        PackageInfo info = c.getPackageManager().getPackageInfo(pkg, 0);
        return info.lastUpdateTime + " " + info.versionCode + " " + Build.FINGERPRINT + " "
                + Locale.getDefault();
    }

    /** For the launcher: changes when kept icons and names would be out of date. */
    public static String look(Context c) {
        Configuration now = c.getResources().getConfiguration();
        return now.locale + " " + (now.uiMode & Configuration.UI_MODE_NIGHT_MASK);
    }

    /** Called by the launcher's native code. Never null. */
    public static String label(Context c, ResolveInfo ri) {
        return label(c, ri.activityInfo.packageName, ri.activityInfo.name, ri);
    }

    /** ri null: the application's name instead of an activity's. */
    static String label(Context c, String pkg, String cls, ResolveInfo ri) {
        PackageManager pm = c.getPackageManager();
        try {
            String key = pkg + "/" + cls, stamp = stamp(c, pkg) + "\n";
            android.content.SharedPreferences saved = c.getSharedPreferences("labels", 0);
            String old = saved.getString(key, null);
            if (old != null && old.startsWith(stamp)) return old.substring(stamp.length());
            CharSequence name = ri != null ? ri.loadLabel(pm)
                    : pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            opened = true;
            saved.edit().putString(key, stamp + name).apply();
            return name.toString();
        } catch (PackageManager.NameNotFoundException gone) {
            return pkg;
        }
    }

    public static boolean opened() {
        boolean was = opened;
        opened = false;
        return was;
    }

    /**
     * Launcher: the file an icon is kept in, a newline, then what that file must start with.
     * The native code reads and writes the file itself (packed, see src/pack.h). Null if the
     * app has gone.
     */
    public static String entry(Context c, ResolveInfo ri, int width) {
        String pkg = ri.activityInfo.packageName, key = pkg + "/" + ri.activityInfo.name;
        try {
            return file(c, key, width) + "\n" + header(c, key, pkg) + " rle1";
        } catch (PackageManager.NameNotFoundException gone) {
            return null;
        }
    }

    /* Also changes with "Icon shapes and zoom" and with dark mode. */
    private static String header(Context c, String key, String pkg)
            throws PackageManager.NameNotFoundException {
        return key + " " + stamp(c, pkg) + " "
                + c.getSharedPreferences("dock", 0).getInt("icon_rev", 0) + " "
                + (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK);
    }

    private static File file(Context c, String key, int width) {
        return new File(c.getCacheDir(), "icon" + width + "_" + Integer.toHexString(key.hashCode()));
    }

    static synchronized boolean load(Context c, String pkg, String cls, Bitmap into) {
        String key = pkg + "/" + cls;
        try {
            DataInputStream in = new DataInputStream(new FileInputStream(file(c, key, into.getWidth())));
            try {
                if (!in.readUTF().equals(header(c, key, pkg))) return false;
                int size = into.getByteCount();
                if (pixels == null || pixels.length < size) pixels = new byte[size];
                in.readFully(pixels, 0, size);
                into.copyPixelsFromBuffer(ByteBuffer.wrap(pixels, 0, size));
                return true;
            } finally {
                in.close();
            }
        } catch (Exception missing) {       /* not saved yet, or cut short: draw it again */
            return false;
        }
    }

    static synchronized void save(Context c, String pkg, String cls, Bitmap icon) {
        String key = pkg + "/" + cls;
        try {
            int size = icon.getByteCount();
            if (pixels == null || pixels.length < size) pixels = new byte[size];
            icon.copyPixelsToBuffer(ByteBuffer.wrap(pixels, 0, size));
            File to = file(c, key, icon.getWidth()), tmp = new File(to.getPath() + ".tmp");
            DataOutputStream out = new DataOutputStream(new FileOutputStream(tmp));
            try {
                out.writeUTF(header(c, key, pkg));
                out.write(pixels, 0, size);
            } finally {
                out.close();
            }
            if (!tmp.renameTo(to)) tmp.delete();
        } catch (Exception full) {          /* only a cache */
            android.util.Log.w("AppDrawer", "icon not saved", full);
        }
    }
}
