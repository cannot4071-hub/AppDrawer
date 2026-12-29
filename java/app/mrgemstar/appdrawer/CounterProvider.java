package app.mrgemstar.appdrawer;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;

/**
 * GemBoard says here whether its DRAM counter is switched on, so that this app can show it
 * beside its own. Only GemBoard is answered.
 */
public class CounterProvider extends ContentProvider {
    @Override public Bundle call(String method, String arg, Bundle extras) {
        requireGemBoard();
        Context c = getContext();
        Bundle answer = new Bundle();
        answer.putBoolean("draws", DockSetup.allowed(c));
        if (!"keyboard".equals(method)) return answer;
        c.getSharedPreferences("dock", Context.MODE_PRIVATE).edit()
                .putBoolean("kb_mem", "on".equals(arg)).apply();
        if (!DockSetup.allowed(c)) return answer;
        Intent dock = new Intent(c, DockService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26 && !DockService.on) c.startForegroundService(dock);
            else c.startService(dock);
        } catch (RuntimeException notNow) {
            /* Android refused a background start: it shows when the dock next runs */
        }
        return answer;
    }

    private void requireGemBoard() {
        String[] names = getContext().getPackageManager().getPackagesForUid(Binder.getCallingUid());
        if (names != null) {
            for (String name : names) if ("app.mrgemstar.keys".equals(name)) return;
        }
        throw new SecurityException("Only GemBoard may do this");
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
