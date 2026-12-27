package app.mrgemstar.appdrawer;

import android.content.Context;
import android.content.pm.PackageManager;
import java.io.*;
import java.util.HashSet;
import java.util.Set;

/**
 * Which apps are kept off the home screen and the dock. A file rather than preferences: two
 * processes use it. Without Seca Phone nothing is hidden, as the menu couldn't be reached.
 */
public final class Hidden {
    private static Set<String> last = new HashSet<String>();

    static boolean seca(Context c) {
        try {
            c.getPackageManager().getPackageInfo("com.seca.phone", 0);
            return true;
        } catch (PackageManager.NameNotFoundException no) {
            return false;
        }
    }

    static Set<String> saved(Context c) {
        Set<String> out = new HashSet<String>();
        try {
            BufferedReader in = new BufferedReader(new FileReader(new File(c.getFilesDir(), "hidden")));
            try {
                for (String line; (line = in.readLine()) != null; ) out.add(line);
            } finally {
                in.close();
            }
        } catch (IOException none) { /* nothing hidden yet */ }
        return out;
    }

    static void save(Context c, Set<String> apps) {
        try {
            File tmp = new File(c.getFilesDir(), "hidden.tmp");
            Writer out = new FileWriter(tmp);
            try {
                for (String pkg : apps) out.write(pkg + "\n");
            } finally {
                out.close();
            }
            tmp.renameTo(new File(c.getFilesDir(), "hidden"));
        } catch (IOException full) {
            android.util.Log.w("AppDrawer", "list not saved", full);
        }
    }

    /** Called by the native code before it lists apps. */
    public static void read(Context c) {
        last = seca(c) ? saved(c) : new HashSet<String>();
    }

    /** The home screen shows what is not hidden; the other grid shows what is. */
    public static boolean shown(String pkg, boolean secret) {
        return last.contains(pkg) == secret;
    }
}
