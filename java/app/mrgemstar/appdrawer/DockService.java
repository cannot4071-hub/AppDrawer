package app.mrgemstar.appdrawer;

import android.app.*;
import android.app.usage.*;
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

/** Right-edge handle that opens a one-column list of apps still running in the background (Shizuku, root or Usage access). */
public class DockService extends Service {
    static boolean on;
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
    private TextView ram;
    private boolean showUsed;
    private final Map<String, Long> closed = new ConcurrentHashMap<String, Long>();  /* when we closed it */
    private final Runnable poll = new Runnable() {          /* keeps the handle up to date */
        public void run() {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power.isInteractive()) { refresh(); updateRam(); }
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
            on = true;
            poll.run();
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        on = false;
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
        ram = null;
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
                goHome();
            }
        });
        if (!onOwnLauncher()) panel.body.addView(home);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        panel.body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));  /* footer stays visible */
        addPinned();
        TextView optimize = label("\u2715", 24);
        optimize.setContentDescription("Close background apps and free RAM");
        optimize.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeAll(); }
        });
        panel.body.addView(optimize);
        ram = label("", 12);
        ram.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showUsed = !showUsed;
                updateRam();
                Toast.makeText(DockService.this, showUsed ? "Switched to usage"
                        : "Switched to allocatable", Toast.LENGTH_SHORT).show();
            }
        });
        panel.body.addView(ram);
        TextView total = label(gb(totalRam()), 12);
        total.setTextColor(0xff999999);
        panel.body.addView(total);
        updateRam();
        fill();
        panel.body.setTranslationX(dp(84));
        handle.setAlpha(0f);       /* stays attached so the drag keeps arriving */
        int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.75f);
        wm.addView(panel, params(dp(84), height, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH));
    }

    /** The chosen shortcut: icon only, outside the scrolling list. */
    private void addPinned() {
        final String pkg = DockSettings.pinned(this);
        if (pkg == null) return;
        final Intent open = getPackageManager().getLaunchIntentForPackage(pkg);
        if (open == null) return;
        ImageView icon = new ImageView(this);
        try { icon.setImageDrawable(Icons.raw(this, pkg)); }
        catch (PackageManager.NameNotFoundException gone) { return; }
        icon.setPadding(0, dp(6), 0, dp(2));
        icon.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closePanel();
                startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        });
        panel.body.addView(icon, new LinearLayout.LayoutParams(-1, dp(56)));
    }

    private void fill() {
        if (list == null) return;
        list.removeAllViews();
        if (running.isEmpty()) list.addView(label(note, 11));
        for (App a : running) addApp(a);
    }

    private ActivityManager.MemoryInfo memory() {
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(m);
        return m;
    }

    /** Physical RAM only; zram/swap is in neither figure. */
    private long totalRam() {
        return Build.VERSION.SDK_INT >= 34 ? memory().advertisedMem : memory().totalMem;
    }

    private static String gb(long bytes) {
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }

    private void updateRam() {
        if (ram == null) return;
        long free = memory().availMem;
        ram.setText(gb(showUsed ? totalRam() - free : free));
    }

    /** Our activity on top gives the process FOREGROUND; the dock service alone ranks lower. */
    private static boolean onOwnLauncher() {
        ActivityManager.RunningAppProcessInfo me = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(me);
        return me.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
    }

    /** Also drops cached processes that are not in Recents. Worker thread. */
    private boolean killCached() {
        try {
            shell("am kill-all");
            return true;
        } catch (Exception e) {
            if (Build.VERSION.SDK_INT >= 34) return false;
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            for (ApplicationInfo a : getPackageManager().getInstalledApplications(0))
                if (!a.packageName.equals(getPackageName())
                        && !a.packageName.equals("moe.shizuku.privileged.api"))
                    am.killBackgroundProcesses(a.packageName);
            return true;
        }
    }

    private void goHome() {
        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** True if the app was closed. Worker thread. */
    private boolean stop(String pkg) {
        try {
            shell("am force-stop " + pkg);
        } catch (Exception e) {
            /* Android 14+ ignores killBackgroundProcesses for other apps */
            if (Build.VERSION.SDK_INT >= 34) return false;
            ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).killBackgroundProcesses(pkg);
        }
        closed.put(pkg, System.currentTimeMillis());
        return true;
    }

    private void closeAll() {
        final List<App> apps = new ArrayList<App>(running);
        final long before = memory().availMem;
        closePanel();           /* the app on screen stays there */
        worker.execute(new Runnable() {
            public void run() {
                int failed = 0;
                Set<String> onScreen = new HashSet<String>();
                boolean hasShell = true;
                try {
                    Pattern p = Pattern.compile("ResumedActivity.*? u\\d+ ([A-Za-z0-9_.]+)/");
                    for (String line : shell("dumpsys activity activities")) {
                        Matcher m = p.matcher(line);
                        if (m.find()) onScreen.add(m.group(1));
                    }
                } catch (Exception e) {
                    hasShell = false;
                }
                /* never force-stop blind: if the screen's app is unknown, only kill cached */
                if (!hasShell || !onScreen.isEmpty())
                    for (App a : apps)
                        if (!onScreen.contains(a.pkg) && !a.pkg.equals("moe.shizuku.privileged.api")
                                && !stop(a.pkg)) failed++;
                boolean cleared = killCached();
                SystemClock.sleep(1500);   /* let the kernel reclaim before measuring */
                long freed = Math.max(0, memory().availMem - before);
                final String message = failed == 0 && cleared ? "Freed " + gb(freed)
                        : "Android 14+ needs Shizuku or root to free RAM";
                ui.post(new Runnable() {
                    public void run() {
                        Toast.makeText(DockService.this, message, Toast.LENGTH_LONG).show();
                        refresh();
                    }
                });
            }
        });
    }

    static boolean usageAllowed(Context c) {
        AppOpsManager ops = (AppOpsManager) c.getSystemService(APP_OPS_SERVICE);
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(),
                c.getPackageName()) == AppOpsManager.MODE_ALLOWED;
    }

    /** Without a shell: apps used since boot, newest first. They may no longer be in memory. */
    private Set<String> usedApps() throws Exception {
        if (!usageAllowed(this)) throw new Exception("no usage access");
        long now = System.currentTimeMillis();
        UsageEvents events = ((UsageStatsManager) getSystemService(USAGE_STATS_SERVICE))
                .queryEvents(now - Math.min(SystemClock.elapsedRealtime(), 86400000L), now);
        final Map<String, Long> last = new HashMap<String, Long>();
        UsageEvents.Event e = new UsageEvents.Event();
        while (events.getNextEvent(e))
            if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND)
                last.put(e.getPackageName(), e.getTimeStamp());
        List<String> order = new ArrayList<String>(last.keySet());
        Collections.sort(order, new Comparator<String>() {
            public int compare(String a, String b) { return last.get(b).compareTo(last.get(a)); }
        });
        PackageManager pm = getPackageManager();
        Set<String> homes = new HashSet<String>();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME), 0)) homes.add(r.activityInfo.packageName);
        Set<String> out = new LinkedHashSet<String>();
        for (String pkg : order) {
            Long at = closed.get(pkg);
            if ((at != null && at >= last.get(pkg)) || homes.contains(pkg)
                    || pkg.equals(getPackageName()) || pkg.equals("com.android.systemui")) continue;
            try {
                if ((pm.getApplicationInfo(pkg, 0).flags & ApplicationInfo.FLAG_STOPPED) == 0) out.add(pkg);
            } catch (PackageManager.NameNotFoundException gone) { /* uninstalled */ }
        }
        return out;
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
                    Set<String> found;
                    try { found = backgroundApps(); }
                    catch (Exception noShell) { found = usedApps(); }
                    for (String pkg : found) {
                        App a = cache.get(pkg);
                        if (a == null) {
                            if (pm.getLaunchIntentForPackage(pkg) == null) continue;
                            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                            a = new App();
                            a.pkg = pkg;
                            a.name = pm.getApplicationLabel(info).toString();
                            a.icon = Icons.raw(DockService.this, pkg);
                            cache.put(pkg, a);
                        }
                        apps.add(a);
                    }
                } catch (Exception e) {
                    problem = "Start Shizuku";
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
                final boolean done = stop(app.pkg);
                ui.post(new Runnable() {
                    public void run() {
                        if (done) {
                            running.remove(app);
                            fill();
                        } else {   /* Android 14+ without Shizuku/root: finish it in App info */
                            closePanel();
                            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:" + app.pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        }
                        Toast.makeText(DockService.this, done ? "Closed " + app.name
                                : "Tap Force stop to close " + app.name, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }
}
