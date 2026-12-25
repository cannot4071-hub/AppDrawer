package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Right-edge handle that opens a one-column list of apps still running in the background (Shizuku or root). */
public class DockService extends Service {
    private WindowManager wm;
    private View handle;
    private Panel panel;
    private LinearLayout list;
    private WindowManager.LayoutParams handleAt;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, App> cache = new HashMap<String, App>();   /* worker thread only */
    private List<App> running = new ArrayList<App>();                     /* UI thread only */
    private String note = "Loading\u2026";

    private boolean touching, busy;
    private final Runnable poll = new Runnable() {          /* keeps the handle up to date */
        public void run() {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power.isInteractive()) refresh();
            ui.postDelayed(this, 3000);
        }
    };

    /** No handle at all while nothing is in the background. */
    private void updateHandle() {
        if (handle == null || panel != null || touching) return;
        boolean empty = running.isEmpty() && !note.startsWith("Start");
        handle.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private static class App {
        String pkg, name;
        Drawable icon;
    }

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
            poll.run();
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        ui.removeCallbacks(poll);
        removePanel();
        worker.shutdown();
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
        g.setStroke(1, 0xff333333);
        return g;
    }

    private void addHandle() {
        final FrameLayout touch = new FrameLayout(this) {
            @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                if (Build.VERSION.SDK_INT >= 29)   /* don't let the back gesture eat the swipe */
                    setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, 0, r - l, b - t)));
            }
        };
        View bar = new View(this);
        bar.setBackground(box(0x99ffffff, dp(3)));
        touch.addView(bar, new FrameLayout.LayoutParams(dp(5), dp(80), Gravity.RIGHT));
        touch.setOnTouchListener(new View.OnTouchListener() {
            float x0, y0;
            int startY, mode;          /* 0 undecided, 1 pulling the panel, 2 moving the handle */
            public boolean onTouch(View v, MotionEvent e) {
                float dx = x0 - e.getRawX(), dy = e.getRawY() - y0;
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) touching = true;
                if (e.getActionMasked() == MotionEvent.ACTION_UP
                        || e.getActionMasked() == MotionEvent.ACTION_CANCEL) touching = false;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        x0 = e.getRawX(); y0 = e.getRawY(); startY = handleAt.y; mode = 0;
                        refresh();
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (mode == 0 && (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(10))) {
                            mode = dx > Math.abs(dy) ? 1 : 2;
                            if (mode == 1) showPanel();
                        }
                        if (mode == 1) slide(dp(84) - dx);
                        if (mode == 2) {
                            handleAt.y = startY + (int) dy;
                            wm.updateViewLayout(handle, handleAt);
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                        if (mode == 1) settle(dx > dp(30));
                        else if (mode == 0) { showPanel(); settle(true); }   /* plain tap */
                        break;
                    case MotionEvent.ACTION_CANCEL:
                        if (mode == 1) settle(false);
                        break;
                }
                return true;
            }
        });
        handle = touch;
        handleAt = params(dp(28), dp(80), 0);
        handle.setVisibility(View.GONE);
        wm.addView(handle, handleAt);
    }

    private void slide(float x) {
        if (panel != null) panel.body.setTranslationX(Math.max(0, Math.min(dp(84), x)));
    }

    private void settle(final boolean open) {
        if (panel == null) return;
        final Panel p = panel;
        p.body.animate().translationX(open ? 0 : dp(84)).setDuration(160)
                .withEndAction(new Runnable() {
                    public void run() { if (!open && panel == p) removePanel(); }
                }).start();
    }

    private void closePanel() { settle(false); }

    private void removePanel() {
        if (panel == null) return;
        wm.removeView(panel);
        panel = null;
        list = null;
        if (handle != null) handle.setAlpha(1f);
        updateHandle();
    }

    /* The window stays put; its content slides, and can be swiped back out. */
    private class Panel extends FrameLayout {
        final LinearLayout body;
        float x0, y0;

        Panel() {
            super(DockService.this);
            body = new LinearLayout(DockService.this);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setBackground(box(0xff000000, dp(16)));
            addView(body, new FrameLayout.LayoutParams(-1, -1));
        }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_OUTSIDE) { closePanel(); return true; }
            return super.dispatchTouchEvent(e);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) { x0 = e.getRawX(); y0 = e.getRawY(); }
            float dx = e.getRawX() - x0;
            return e.getAction() == MotionEvent.ACTION_MOVE && dx > dp(12)
                    && dx > Math.abs(e.getRawY() - y0);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float dx = e.getRawX() - x0;
            if (e.getAction() == MotionEvent.ACTION_DOWN) { x0 = e.getRawX(); y0 = e.getRawY(); }
            else if (e.getAction() == MotionEvent.ACTION_MOVE) slide(dx);
            else settle(dx < dp(30));
            return true;
        }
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

    private void showPanel() {
        if (panel != null) removePanel();
        panel = new Panel();
        TextView home = label("\u2302", 28);          /* leave the app, go to the launcher */
        home.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closePanel();
                startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        });
        panel.body.addView(home);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        panel.body.addView(scroll);
        fill();
        panel.body.setTranslationX(dp(84));
        handle.setAlpha(0f);       /* stays attached so the drag keeps arriving */
        int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.75f);
        wm.addView(panel, params(dp(84), height, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH));
    }

    private void fill() {
        if (list == null) return;
        list.removeAllViews();
        if (running.isEmpty()) list.addView(label(note, 11));
        for (App a : running) addApp(a);
    }

    static boolean shizukuReady() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static List<String> read(InputStream in) throws IOException {
        List<String> out = new ArrayList<String>();
        BufferedReader r = new BufferedReader(new InputStreamReader(in));
        for (String line; (line = r.readLine()) != null; ) out.add(line);
        r.close();
        return out;
    }

    /** Runs a command through Shizuku (no root needed), otherwise through su. */
    private static List<String> shell(String command) throws Exception {
        List<String> out;
        int code;
        if (shizukuReady()) {
            IRemoteProcess p = IShizukuService.Stub.asInterface(Shizuku.getBinder())
                    .newProcess(new String[] {"sh", "-c", command}, null, null);
            out = read(new ParcelFileDescriptor.AutoCloseInputStream(p.getInputStream()));
            code = p.waitFor();
            p.destroy();
        } else {
            java.lang.Process p = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            out = read(p.getInputStream());
            code = p.waitFor();
        }
        if (code != 0) throw new Exception("command failed");
        return out;
    }

    /** Packages that are in the system's Recents list AND still have a live process. */
    private Set<String> backgroundApps() throws Exception {
        Set<String> alive = new HashSet<String>();
        for (String line : shell("ps -A -o NAME")) alive.add(line.trim().split(":")[0]);

        Pattern start = Pattern.compile("\\* Recent #\\d+:.*");
        Pattern affinity = Pattern.compile("\\b[AI]=(?:\\d+:)?([A-Za-z0-9_.]+)");
        Pattern component = Pattern.compile("(?:realActivity|mActivityComponent|cmp)=\\{?([A-Za-z0-9_.]+)/");
        List<String> tasks = new ArrayList<String>();
        String found = null;
        boolean exact = false;
        for (String line : shell("dumpsys activity recents")) {
            if (start.matcher(line.trim()).matches()) {
                if (found != null) tasks.add(found);
                Matcher m = affinity.matcher(line);
                found = m.find() ? m.group(1) : null;
                exact = false;
            } else if (!exact) {
                Matcher m = component.matcher(line);
                if (m.find()) { found = m.group(1); exact = true; }
            }
        }
        if (found != null) tasks.add(found);

        Set<String> out = new LinkedHashSet<String>();
        for (String pkg : tasks)
            if (alive.contains(pkg) && !pkg.equals(getPackageName())
                    && !pkg.equals("com.android.systemui")) out.add(pkg);
        return out;
    }

    private void refresh() {
        if (busy) return;
        busy = true;
        worker.execute(new Runnable() {
            public void run() {
                final List<App> apps = new ArrayList<App>();
                String problem = "Nothing running";
                PackageManager pm = getPackageManager();
                try {
                    for (String pkg : backgroundApps()) {
                        App a = cache.get(pkg);
                        if (a == null) {
                            if (pm.getLaunchIntentForPackage(pkg) == null) continue;
                            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                            a = new App();
                            a.pkg = pkg;
                            a.name = pm.getApplicationLabel(info).toString();
                            a.icon = pm.getApplicationIcon(info);
                            cache.put(pkg, a);
                        }
                        apps.add(a);
                    }
                } catch (Exception e) {
                    problem = "Start Shizuku, then tap Smart Dock";
                }
                final String message = problem;
                ui.post(new Runnable() {
                    public void run() {
                        boolean same = apps.equals(running) && message.equals(note);
                        running = apps;
                        note = message;
                        if (!same) fill();
                        busy = false;
                        updateHandle();
                    }
                });
            }
        });
    }

    private void addApp(final App app) {
        final String pkg = app.pkg;
        final LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setPadding(0, dp(8), 0, 0);
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(app.icon);
        item.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
        item.addView(label(app.name, 11));
        final Runnable close = new Runnable() {
            public void run() {
                item.setPressed(false);
                item.setTag("held");
                item.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                forceStop(app);
            }
        };
        item.setOnTouchListener(new View.OnTouchListener() {
            float y0;
            public boolean onTouch(View v, MotionEvent e) {
                int a = e.getAction();
                if (a == MotionEvent.ACTION_DOWN) {
                    y0 = e.getRawY();
                    v.setTag(null);
                    v.animate().alpha(0.2f).setDuration(2000).start();   /* fades while held */
                    ui.postDelayed(close, 2000);
                } else if (a != MotionEvent.ACTION_MOVE || Math.abs(e.getRawY() - y0) > dp(10)) {
                    ui.removeCallbacks(close);
                    v.animate().cancel();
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

    private void forceStop(final App app) {
        worker.execute(new Runnable() {
            public void run() {
                boolean ok = true;
                try {
                    shell("am force-stop " + app.pkg);
                } catch (Exception e) {
                    ok = false;
                }
                final boolean done = ok;
                ui.post(new Runnable() {
                    public void run() {
                        if (done) {
                            running.remove(app);
                            fill();
                        }
                        Toast.makeText(DockService.this, done ? "Closed " + app.name
                                : "Could not close: check Shizuku or root", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }
}
