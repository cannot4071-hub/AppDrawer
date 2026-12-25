package app.mrgemstar.appdrawer;

import android.app.*;
import android.app.usage.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Right-edge handle that opens a one-column list of recently used apps. */
public class DockService extends Service {
    private WindowManager wm;
    private View handle, panel;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<String, Long> closed = new HashMap<String, Long>();

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (!DockSetup.allowed(this)) { stopSelf(); return START_NOT_STICKY; }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("dock", "Smart Dock",
                NotificationManager.IMPORTANCE_MIN));
        startForeground(1, new Notification.Builder(this, "dock")
                .setSmallIcon(android.R.drawable.ic_menu_sort_by_size)
                .setContentTitle("Smart Dock is running").build());
        if (wm == null) {
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            addHandle();
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        closePanel();
        if (handle != null) wm.removeView(handle);
        super.onDestroy();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private WindowManager.LayoutParams params(int w, int h, int flags) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | flags, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        return p;
    }

    private static GradientDrawable box(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private void addHandle() {
        FrameLayout touch = new FrameLayout(this);
        View bar = new View(this);
        bar.setBackground(box(0x99ffffff, dp(3)));
        touch.addView(bar, new FrameLayout.LayoutParams(dp(5), dp(80), Gravity.RIGHT));
        touch.setOnTouchListener(new View.OnTouchListener() {
            float x0;
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) x0 = e.getRawX();
                if (e.getAction() == MotionEvent.ACTION_MOVE && x0 - e.getRawX() > dp(24)) openPanel();
                return true;
            }
        });
        handle = touch;
        wm.addView(handle, params(dp(20), dp(80), 0));
    }

    private void closePanel() {
        if (panel == null) return;
        wm.removeView(panel);
        panel = null;
        if (handle != null) handle.setVisibility(View.VISIBLE);
    }

    private TextView label(String s, int size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(-1);
        t.setTextSize(size);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(2), dp(6), dp(2), dp(6));
        return t;
    }

    private void openPanel() {
        if (panel != null) return;
        LinearLayout root = new LinearLayout(this) {
            @Override public boolean dispatchTouchEvent(MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_OUTSIDE) { closePanel(); return true; }
                return super.dispatchTouchEvent(e);
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(box(0xee161b24, dp(16)));

        TextView home = label("\u2302", 28);          /* leave the app, go to the launcher */
        home.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closePanel();
                startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        });
        root.addView(home);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (String pkg : recentApps()) addApp(list, pkg);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        root.addView(scroll);

        panel = root;
        handle.setVisibility(View.GONE);
        int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.75f);
        wm.addView(panel, params(dp(84), height, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH));
    }

    private List<String> recentApps() {
        UsageStatsManager um = (UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
        long now = System.currentTimeMillis();
        UsageEvents events = um.queryEvents(now - 24L * 3600 * 1000, now);
        final Map<String, Long> last = new HashMap<String, Long>();
        UsageEvents.Event e = new UsageEvents.Event();
        while (events.getNextEvent(e))
            if (e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED)
                last.put(e.getPackageName(), e.getTimeStamp());

        Set<String> skip = new HashSet<String>();
        skip.add(getPackageName());
        skip.add("com.android.systemui");   // launchers have no launch intent, so drop out below

        List<String> out = new ArrayList<String>();
        for (Map.Entry<String, Long> a : last.entrySet()) {
            Long shut = closed.get(a.getKey());
            if (!skip.contains(a.getKey()) && (shut == null || a.getValue() > shut)
                    && getPackageManager().getLaunchIntentForPackage(a.getKey()) != null)
                out.add(a.getKey());
        }
        Collections.sort(out, new Comparator<String>() {
            public int compare(String a, String b) { return last.get(b).compareTo(last.get(a)); }
        });
        return out;
    }

    private void addApp(final LinearLayout list, final String pkg) {
        PackageManager pm = getPackageManager();
        final LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setPadding(0, dp(8), 0, 0);
        try {
            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(pm.getApplicationIcon(info));
            item.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
            item.addView(label(pm.getApplicationLabel(info).toString(), 11));
        } catch (PackageManager.NameNotFoundException gone) {
            return;
        }
        final Runnable close = new Runnable() {
            public void run() {
                item.setPressed(false);
                item.setTag("held");
                forceStop(pkg, list, item);
            }
        };
        item.setOnTouchListener(new View.OnTouchListener() {
            float y0;
            public boolean onTouch(View v, MotionEvent e) {
                int a = e.getAction();
                if (a == MotionEvent.ACTION_DOWN) {
                    y0 = e.getRawY();
                    v.setTag(null);
                    v.setAlpha(0.6f);
                    ui.postDelayed(close, 2000);
                } else if (a != MotionEvent.ACTION_MOVE || Math.abs(e.getRawY() - y0) > dp(10)) {
                    ui.removeCallbacks(close);
                    v.setAlpha(1f);
                    if (a == MotionEvent.ACTION_UP && v.getTag() == null
                            && Math.abs(e.getRawY() - y0) <= dp(10)) {
                        closePanel();
                        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                        if (i != null) startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }
                }
                return true;
            }
        });
        list.addView(item);
    }

    /** Only root may stop another app. Without it, show App info so the user can. */
    private void forceStop(final String pkg, final LinearLayout list, final View item) {
        new Thread() {
            public void run() {
                boolean ok = false;
                try {
                    ok = new ProcessBuilder("su", "-c", "am force-stop " + pkg).start().waitFor() == 0;
                } catch (Exception noRoot) { }
                final boolean done = ok;
                ui.post(new Runnable() {
                    public void run() {
                        if (done) {
                            closed.put(pkg, System.currentTimeMillis());
                            list.removeView(item);
                        } else {
                            closePanel();
                            Toast.makeText(DockService.this, "No root access: use Force stop here",
                                    Toast.LENGTH_LONG).show();
                            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        }
                    }
                });
            }
        }.start();
    }
}
