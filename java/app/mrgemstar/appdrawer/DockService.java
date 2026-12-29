package app.mrgemstar.appdrawer;

import android.media.AudioManager;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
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
    static boolean on;
    private static final int PANEL_DP = 84;
    private static final float OPEN_AT = 0.4f;      /* share of the panel to drag out */
    private static final int HOLD_MS = 800;         /* hold an icon this long to close the app */
    private WindowManager wm;
    private View handle, bar;
    private Panel panel;
    private LinearLayout list;
    private WindowManager.LayoutParams handleAt;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, App> cache = new HashMap<String, App>();   /* worker thread only */
    private List<App> running = new ArrayList<App>();                     /* UI thread only */
    private static final String ALLOW = "Tap to allow";   /* opens "Usage access" */
    private volatile boolean recentOnly;                 /* the list is by usage, not processes */
    private String note = "Loading\u2026";

    private boolean touching, busy;
    private int iconRev;               /* worker thread only */
    private boolean atHome;            /* our launcher is on screen, as it last told us */
    private boolean revealing;         /* this gesture started on the hidden button */
    private final Runnable hide = new Runnable() {
        public void run() {
            if (bar == null) return;
            bar.setVisibility(View.INVISIBLE);
            addTapZone();
        }
    };
    private View tapZone;              /* only exists while the button is hidden */

    /* While a phone or app call rings or runs, nothing of ours is left over the screen. */
    private boolean inCall;
    private Object modeListener;       /* Android 12+ tells us; older versions are asked */
    private final Runnable askCalls = new Runnable() {
        public void run() {
            callChanged(Calls.active(DockService.this));
            ui.postDelayed(this, 1000);
        }
    };

    private void watchCalls() {
        inCall = Calls.active(this);
        if (Build.VERSION.SDK_INT < 31) {
            ui.postDelayed(askCalls, 1000);
            return;
        }
        AudioManager.OnModeChangedListener listener = new AudioManager.OnModeChangedListener() {
            public void onModeChanged(int mode) { callChanged(mode != AudioManager.MODE_NORMAL); }
        };
        ((AudioManager) getSystemService(AUDIO_SERVICE))
                .addOnModeChangedListener(getMainExecutor(), listener);
        modeListener = listener;
    }

    private void callChanged(boolean call) {
        if (call == inCall) return;
        inCall = call;
        if (wm == null) return;
        if (call) {
            ui.removeCallbacks(hide);
            touching = false;
            removePanel();
            removeTapZone();
            dismissNotice();
            if (handle != null) handle.setVisibility(View.GONE);
        } else {
            if (handle != null) {
                handle.setVisibility(View.VISIBLE);
                arm();
            }
            showBootNotice();
        }
        memoryCounter();
    }

    private void dismissNotice() {
        if (notice == null) return;
        notice.dismiss();               /* not marked as read: it comes back at home */
        notice = null;
    }

    /** Optional: a tap anywhere down the right side brings the button back. */
    private void addTapZone() {
        if (inCall || tapZone != null || !getSharedPreferences("dock", MODE_PRIVATE).getBoolean("tapzone", false))
            return;
        tapZone = new View(this);
        tapZone.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ui.post(new Runnable() {             /* not while it is handling the touch */
                    public void run() { arm(); }
                });
            }
        });
        wm.addView(tapZone, params(DockSettings.tapWidth(this),
                WindowManager.LayoutParams.MATCH_PARENT, 0));
    }

    private void removeTapZone() {
        if (tapZone == null) return;
        wm.removeView(tapZone);
        tapZone = null;
    }

    /** Show the button, then start the one-shot timer if it is allowed to go away. */
    private void arm() {
        if (bar == null) return;
        ui.removeCallbacks(hide);
        removeTapZone();
        bar.setVisibility(View.VISIBLE);
        SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        if (prefs.getBoolean("autohide", false) && !atHome && panel == null && !touching)
            ui.postDelayed(hide, prefs.getInt("hide_ms", 2000));
    }
    private TextView ram;
    private boolean showUsed;
    private final Runnable poll = new Runnable() {          /* keeps the handle up to date */
        public void run() {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (panel == null) return;
            if (power.isInteractive()) updateRam();
            ui.postDelayed(this, 3000);
        }
    };

    /** The handle is always there. */
    private void updateHandle() {
        if (handle == null || panel != null || touching || inCall) return;
        handle.setVisibility(View.VISIBLE);
        arm();
    }

    private static class App {
        String pkg, name;
        Drawable icon;
    }

    @Override public IBinder onBind(Intent i) { return null; }

    /* Shizuku starting, stopping or being allowed can change which process limit is wanted. */
    private final Shizuku.OnBinderReceivedListener shizukuOn = new Shizuku.OnBinderReceivedListener() {
        public void onBinderReceived() { processLimit(); }
    };
    private final Shizuku.OnBinderDeadListener shizukuOff = new Shizuku.OnBinderDeadListener() {
        public void onBinderDead() { processLimit(); }
    };
    private final Shizuku.OnRequestPermissionResultListener shizukuAllowed =
            new Shizuku.OnRequestPermissionResultListener() {
                public void onRequestPermissionResult(int code, int result) {
                    processLimit();
                }
            };

    /** It can ask Shizuku, so it waits while the dock is hidden. */
    private void processLimit() {
        if (!hidden()) ProcessLimit.apply(this, null);
    }

    /** "Hide Smart Dock in horizontal" is on and the screen is sideways. */
    private boolean hidden() {
        return getSharedPreferences("dock", MODE_PRIVATE).getBoolean("hide_land", false)
                && getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_LANDSCAPE;
    }

    /** Puts the button up, or takes every dock window down and lets the icons go. */
    private void placeHandle() {
        if (!hidden()) {
            if (handle == null) {
                addHandle();
                if (inCall) handle.setVisibility(View.GONE);
            }
            return;
        }
        if (handle == null) return;
        touching = false;
        removePanel();
        removeTapZone();
        ui.removeCallbacks(hide);
        ui.removeCallbacks(poll);
        wm.removeViewImmediate(handle);
        handle = null;
        bar = null;
        dropIcons();
    }

    @Override public void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        if (wm == null) return;
        removePanel();                      /* its height belongs to the old orientation */
        placeHandle();
        if (handle != null) {
            styleHandle();
            arm();
        }
        if (getSharedPreferences("dock", MODE_PRIVATE).getBoolean("hide_land", false))
            processLimit();                 /* catches up on returning to upright */
    }

    @Override public void onCreate() {
        super.onCreate();
        Shizuku.addBinderReceivedListenerSticky(shizukuOn);
        Shizuku.addBinderDeadListener(shizukuOff);
        Shizuku.addRequestPermissionResultListener(shizukuAllowed);
        watchCalls();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String action = i == null ? null : i.getAction();   /* sent by the launcher */
        if ("app.mrgemstar.appdrawer.DOCK".equals(action)) Welcome.firstLaunch(this);
        processLimit();                                     /* needs no overlay permission */
        if (!DockSetup.allowed(this)) {
            if ("app.mrgemstar.appdrawer.DOCK".equals(action)) remindWithoutOverlay();
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel("dock", "Smart Dock",
                    NotificationManager.IMPORTANCE_MIN));
            builder = new Notification.Builder(this, "dock");
        } else {
            builder = new Notification.Builder(this).setPriority(Notification.PRIORITY_MIN);
        }
        startForeground(1, builder
                .setSmallIcon(android.R.drawable.ic_menu_sort_by_size)
                .setContentTitle("Smart Dock is running").build());
        if (wm == null) {
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            on = true;
        }
        placeHandle();
        switchRenderer();
        styleHandle();                  /* again each start: the setting may have changed */
        if ("app.mrgemstar.appdrawer.DOCK".equals(action)) {
            atHome = true;
            /* back home: the message may return (not for the focus blip as it closes) */
            if (android.os.SystemClock.uptimeMillis() - snoozedAt > 3000) snoozedUntil = 0;
        }
        else if ("app.mrgemstar.appdrawer.DOCK_AWAY".equals(action)) {
            atHome = false;
            dismissNotice();    /* it covers the whole screen: never over another app or a call */
            if (panel == null) dropIcons();         /* doze while another app is in use */
        }
        arm();
        memoryCounter();
        showBootNotice();
        return START_STICKY;
    }

    /** A window keeps its renderer for life, so the handle is taken down and put back. */
    private void switchRenderer() {
        int gpu = WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        if (handle == null || touching
                || ((handleAt.flags & gpu) != 0) == DockSettings.gpu(this, "gpu_dock")) return;
        removePanel();
        removeTapZone();
        wm.removeViewImmediate(handle);
        handleAt.flags ^= gpu;
        wm.addView(handle, handleAt);
    }

    private MemoryCounter counter;      /* stays null, and unloaded, while switched off */

    private void memoryCounter() {
        SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        boolean gpu = DockSettings.gpu(this, "gpu_counter");
        if (counter != null && counter.gpu != gpu) {
            counter.remove();
            counter = null;
        }
        boolean memory = prefs.getBoolean("mem_on", false), fps = prefs.getBoolean("fps_on", false);
        boolean keyboard = prefs.getBoolean("kb_mem", false);   /* GemBoard's counter */
        if ((memory || fps || keyboard) && !inCall) {
            if (counter == null) counter = new MemoryCounter(this, overlayType(), gpu);
            counter.update(prefs.getInt("mem_ms", 1000), atHome, memory, fps, keyboard);
        } else if (counter != null) {
            counter.remove();
            counter = null;
        }
    }

    private AlertDialog notice;
    private long snoozedAt, snoozedUntil;      /* after "Open Developer Options" */

    /** Once per restart: on Android 14+ always, before that only while the limit isn't allowed. */
    private void showBootNotice() {
        if (notice != null || !atHome || inCall) return;
        if (Build.VERSION.SDK_INT < 34 && ProcessLimit.granted(this)) return;
        final SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        final String boot = ProcessLimit.boot(this);
        if (!prefs.getBoolean("bootmsg", true)) return;     /* switched off in Debug options */
        if (boot.equals(prefs.getString("noticed_boot", ""))) return;
        if (android.os.SystemClock.uptimeMillis() < snoozedUntil) return;
        notice = DockSettings.restartMessage(new AlertDialog.Builder(this, DockSettings.classic(this)
                ? DockSettings.dialogTheme() : android.R.style.Theme_DeviceDefault_Dialog_Alert));
        notice.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        DockSettings.showRestartMessage(notice, new Runnable() {
            public void run() { prefs.edit().putString("noticed_boot", boot).apply(); }
        }, new Runnable() {
            public void run() {
                /* out of the way while the setting is changed; it is not marked as read */
                notice.dismiss();
                notice = null;
                snoozedAt = android.os.SystemClock.uptimeMillis();
                snoozedUntil = snoozedAt + 5 * 60 * 1000;
                DockSettings.developerOptions(DockService.this);
            }
        });
    }

    /** No overlay permission, so no notice over the screen: use the how-to window instead. */
    private void remindWithoutOverlay() {
        SharedPreferences prefs = getSharedPreferences("dock", MODE_PRIVATE);
        String boot = ProcessLimit.boot(this);
        if (ProcessLimit.granted(this) || !prefs.getBoolean("bootmsg", true)
                || boot.equals(prefs.getString("noticed_boot", ""))) return;
        prefs.edit().putString("noticed_boot", boot).apply();
        Welcome.show(this);
    }

    /** Under memory pressure, drop the icons; the next opening reloads them. */
    @Override public void onTrimMemory(int level) {
        if (panel == null) dropIcons();
    }

    private void dropIcons() {
        if (worker.isShutdown()) return;
        running = new ArrayList<App>();
        note = "Loading\u2026";                  /* shown until the next opening has its list */
        worker.execute(new Runnable() {
            public void run() {
                cache.clear();
                System.gc();
            }
        });
    }

    @Override public void onDestroy() {
        on = false;
        Shizuku.removeBinderReceivedListener(shizukuOn);
        Shizuku.removeBinderDeadListener(shizukuOff);
        Shizuku.removeRequestPermissionResultListener(shizukuAllowed);
        ui.removeCallbacks(poll);
        ui.removeCallbacks(askCalls);
        if (Build.VERSION.SDK_INT >= 31 && modeListener != null)
            ((AudioManager) getSystemService(AUDIO_SERVICE)).removeOnModeChangedListener(
                    (AudioManager.OnModeChangedListener) modeListener);
        removePanel();
        ui.removeCallbacks(hide);
        removeTapZone();
        if (counter != null) counter.remove();
        counter = null;
        bar = null;
        if (notice != null) notice.dismiss();
        worker.shutdown();
        if (handle != null) wm.removeView(handle);
        super.onDestroy();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private WindowManager.LayoutParams params(int w, int h, int flags) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, h,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | flags
                        | (DockSettings.gpu(this, "gpu_dock")
                                ? WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED : 0),
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        return p;
    }

    @SuppressWarnings("deprecation")
    private static int overlayType() {
        return Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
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
        bar = new View(this);
        touch.addView(bar, new FrameLayout.LayoutParams(dp(5), dp(80), Gravity.RIGHT));
        touch.setOnTouchListener(new View.OnTouchListener() {
            float x0, y0;
            int startY, mode;          /* 0 undecided, 1 pulling the panel, 2 moving the handle */
            public boolean onTouch(View v, MotionEvent e) {
                float dx = x0 - e.getRawX(), dy = e.getRawY() - y0;
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) touching = true;
                if (e.getActionMasked() == MotionEvent.ACTION_UP
                        || e.getActionMasked() == MotionEvent.ACTION_CANCEL) touching = false;
                /* hidden: the window stays but draws nothing. A swipe only brings it back. */
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    revealing = bar.getVisibility() != View.VISIBLE;
                    ui.removeCallbacks(hide);
                }
                if (revealing) {
                    if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        x0 = e.getRawX(); y0 = e.getRawY();
                    } else if (Math.abs(x0 - e.getRawX()) > dp(6) || Math.abs(dy) > dp(6)) {
                        bar.setVisibility(View.VISIBLE);
                    }
                    if (!touching && bar.getVisibility() == View.VISIBLE) arm();
                    return true;
                }
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        x0 = e.getRawX(); y0 = e.getRawY(); startY = handleAt.y; mode = 0;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (mode == 0 && (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(10))) {
                            mode = dx > Math.abs(dy) ? 1 : 2;
                            if (mode == 1) showPanel();
                        }
                        if (mode == 1) slide(dp(PANEL_DP) - dx);
                        if (mode == 2) {
                            int reach = (getResources().getDisplayMetrics().heightPixels - handleAt.height) / 2;
                            handleAt.y = Math.max(-reach, Math.min(reach, startY + (int) dy));
                            wm.updateViewLayout(handle, handleAt);
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                        /* a tap does nothing; the panel opens only if pulled far enough */
                        if (mode == 1) settle(dx >= dp(PANEL_DP) * OPEN_AT);
                        break;
                    case MotionEvent.ACTION_CANCEL:
                        if (mode == 1) settle(false);
                        break;
                }
                if (!touching) arm();
                return true;
            }
        });
        handle = touch;
        handleAt = params(dp(28), dp(80), 0);
        handle.setVisibility(View.VISIBLE);
        wm.addView(handle, handleAt);
    }

    private static GradientDrawable shade(int top, int bottom, int edge, float radius) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {top, bottom});
        g.setCornerRadius(radius);
        g.setStroke(1, edge);
        return g;
    }

    /** Classic: the yellow-orange of the old sliders. Otherwise the translucent white bar. */
    private void styleHandle() {
        if (bar == null) return;
        bar.setBackground(DockSettings.classic(this)
                ? shade(0xffffe35a, 0xffff9a00, 0xff8a5a00, dp(2))
                : box(0x99ffffff, dp(3)));
        int w = DockSettings.handleWidth(this), h = DockSettings.handleHeight(this);
        bar.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.RIGHT));
        handleAt.width = Math.max(dp(28), w);       /* never a smaller touch target */
        handleAt.height = h;
        wm.updateViewLayout(handle, handleAt);
    }

    /** Home and close: old-style buttons that light up yellow while held, or plain symbols. */
    private TextView action(String symbol, int size) {
        if (!DockSettings.classic(this)) {
            TextView plain = label(symbol, size);
            plain.setPadding(dp(2), 0, dp(2), 0);
            return plain;
        }
        Button b = new Button(new ContextThemeWrapper(this, android.R.style.Theme_Black));
        b.setText(symbol);
        b.setTextSize(size - 4);
        /* our own background: the theme's art spilled over the dock's edges */
        StateListDrawable face = new StateListDrawable();
        face.addState(new int[] {android.R.attr.state_pressed},
                shade(0xfffff27a, 0xffffa800, 0xffffd000, dp(5)));
        face.addState(new int[0], shade(0xfff0f0f0, 0xffb4b4b4, 0xff6e6e6e, dp(5)));
        b.setBackground(face);
        b.setTextColor(0xff000000);
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams inside = new LinearLayout.LayoutParams(-1, dp(36));
        inside.setMargins(dp(8), dp(2), dp(8), dp(2));      /* clear of the border and corners */
        b.setLayoutParams(inside);
        return b;
    }

    private void slide(float x) {
        if (panel != null) panel.body.setTranslationX(Math.max(0, Math.min(dp(PANEL_DP), x)));
    }

    private void settle(final boolean open) {
        if (panel == null) return;
        final Panel p = panel;
        p.body.animate().translationX(open ? 0 : dp(PANEL_DP)).setDuration(160)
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
        if (getSharedPreferences("dock", MODE_PRIVATE).getBoolean("unload", true)) dropIcons();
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
        if (DockSettings.classic(this))
            panel.body.setBackground(shade(0xf2484848, 0xf2101010, 0xff8c8c8c, dp(6)));
        TextView home = action("\u2302", 28);          /* leave the app, go to the launcher */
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
        addShizukuHint();
        addPinned();
        addKeyboardSwitch();
        TextView optimize = action("\u2715", 24);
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
        ram.setPadding(dp(2), dp(1), dp(2), dp(1));
        panel.body.addView(ram);
        TextView total = label(gb(totalRam()), 12);
        total.setTextColor(0xff999999);
        total.setPadding(dp(2), dp(1), dp(2), dp(3));
        panel.body.addView(total);
        ui.removeCallbacks(poll);
        poll.run();                 /* RAM figures, only while the panel is up */
        refresh();                  /* the one Shizuku query per opening */
        fill();
        panel.body.setTranslationX(dp(PANEL_DP));
        handle.setAlpha(0f);       /* stays attached so the drag keeps arriving */
        /* sideways: taller share than upright, but clear of the status bar and screen edges */
        boolean sideways = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        int height = (int) (getResources().getDisplayMetrics().heightPixels
                * (sideways ? 0.80f : 0.75f));
        wm.addView(panel, params(dp(PANEL_DP), height, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH));
    }

    /** A reminder while Shizuku is off, as closing apps needs it. Can be hidden in Debug options. */
    private void addShizukuHint() {
        if (Shizuku.pingBinder() || getSharedPreferences("dock", MODE_PRIVATE)
                .getBoolean("hide_shizuku_hint", false)) return;
        TextView hint = label("Turn on Shizuku", 10);
        hint.setSingleLine(false);              /* wraps rather than cuts off with large fonts */
        hint.setTextColor(0xff999999);
        panel.body.addView(hint);
    }

    /** The chosen shortcut: icon only, outside the scrolling list. */
    private void addPinned() {
        final String pkg = DockSettings.pinned(this);
        if (pkg == null) return;
        final Intent open = getPackageManager().getLaunchIntentForPackage(pkg);
        if (open == null) return;
        ImageView icon = new ImageView(this);
        try { icon.setImageDrawable(Icons.raw(this, pkg, 48)); }
        catch (PackageManager.NameNotFoundException gone) { return; }
        icon.setPadding(0, dp(2), 0, dp(2));
        icon.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closePanel();
                startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        });
        panel.body.addView(icon, new LinearLayout.LayoutParams(-1, dp(44)));
    }

    private static final Uri KEYBOARD = Uri.parse("content://app.mrgemstar.keys.layout");

    /** Asks GemBoard ("get") or tells it ("set"). Null if it is missing or says no. */
    private Bundle keyboard(String method, String arg) {
        try {
            return getContentResolver().call(KEYBOARD, method, arg, null);
        } catch (RuntimeException missing) {
            return null;
        }
    }

    /** ON keeps GemBoard in QWERTY, OFF shuffles it. Shown only if GemBoard allows it. */
    private void addKeyboardSwitch() {
        Bundle now = keyboard("get", null);
        if (now == null || !now.getBoolean("enabled")) return;
        boolean on = now.getBoolean("on");
        final SeekBar toggle = new SeekBar(new ContextThemeWrapper(this, android.R.style.Theme_Black));
        toggle.setMax(1);                                /* 0 is off, 1 is on */
        toggle.setProgress(on ? 1 : 0);
        toggle.setPadding(dp(16), dp(4), dp(16), dp(4));
        toggle.setContentDescription("GemBoard normal QWERTY layout");
        toggle.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                Bundle answer = keyboard("set", progress == 1 ? "on" : "off");
                /* show what GemBoard really has, not what was asked for */
                boolean is = answer != null && answer.getBoolean("enabled")
                        && answer.getBoolean("on");
                if (is != (progress == 1)) s.setProgress(is ? 1 : 0);
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        panel.body.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
    }

    private void fill() {
        if (list == null) return;
        list.removeAllViews();
        if (recentOnly && !running.isEmpty()) list.addView(label("Recent", 10));
        if (running.isEmpty()) {
            TextView message = label(note, 11);
            if (note.equals(ALLOW)) message.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    closePanel();
                    try {
                        startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (ActivityNotFoundException missing) {
                        Welcome.show(DockService.this);
                    }
                }
            });
            list.addView(message);
        }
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
        return true;
    }

    private void closeAll() {
        final List<App> apps = new ArrayList<App>(running);
        final long before = memory().availMem;
        closePanel();           /* the app on screen stays there */
        worker.execute(new Runnable() {
            public void run() {
                int failed = 0, kept = 0;
                final Set<String> onScreen = new HashSet<String>();
                boolean hasShell = true;
                try {
                    final Pattern p = Pattern.compile("ResumedActivity.*? u\\d+ ([A-Za-z0-9_.]+)/");
                    shell("dumpsys activity activities", new RunningApps.Lines() {
                        public void add(String line) {
                            Matcher m = p.matcher(line);
                            if (m.find()) onScreen.add(m.group(1));
                        }
                    });
                } catch (Exception e) {
                    hasShell = false;
                }
                /* never force-stop blind: if the screen's app is unknown, only kill cached */
                if (!hasShell || !onScreen.isEmpty())
                    for (App a : apps) {
                        if (onScreen.contains(a.pkg) || a.pkg.equals("moe.shizuku.privileged.api"))
                            continue;
                        if (Calls.handledBy(DockService.this, a.pkg)) kept++;
                        else if (!stop(a.pkg)) failed++;
                    }
                boolean cleared = killCached();
                SystemClock.sleep(1500);   /* let the kernel reclaim before measuring */
                long freed = Math.max(0, memory().availMem - before);
                final String message = failed == 0 && cleared ? "Freed " + gb(freed)
                        + (kept > 0 ? ". Calling apps left open" : "")
                        : "Android 14+ needs Shizuku or root to free RAM";
                ui.post(new Runnable() {
                    public void run() {
                        Toast.makeText(DockService.this, message, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    static boolean shizukuReady() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void read(InputStream in, RunningApps.Lines out) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in));
        try {
            for (String line; (line = r.readLine()) != null; ) if (out != null) out.add(line);
        } finally {
            r.close();
        }
    }

    /** For commands whose output is not wanted. */
    static void shell(String command) throws Exception { shell(command, null); }

    /** Runs a command through Shizuku (no root needed), otherwise through su. */
    static void shell(String command, RunningApps.Lines out) throws Exception {
        int code;
        if (shizukuReady()) {
            IRemoteProcess p = IShizukuService.Stub.asInterface(Shizuku.getBinder())
                    .newProcess(new String[] {"sh", "-c", "exec 2>&1\n" + command}, null, null);
            try {
                read(new ParcelFileDescriptor.AutoCloseInputStream(p.getInputStream()), out);
                code = p.waitFor();
            } finally {
                p.destroy();
            }
        } else {
            java.lang.Process p = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            read(p.getInputStream(), out);
            code = p.waitFor();
        }
        if (code != 0) throw new Exception("command failed");
    }

    /** Apps that are in the system's Recents list AND still loaded. See RunningApps. */
    private Set<String> backgroundApps() throws Exception {
        RunningApps apps = new RunningApps();
        shell(Build.VERSION.SDK_INT >= 26 ? "ps -A -o NAME" : "ps", apps.ps);
        shell("dumpsys activity activities", apps.activities);
        shell("dumpsys activity recents", apps.tasks);
        return others(apps.found());
    }

    private Set<String> others(Set<String> found) {
        found.remove(getPackageName());
        found.remove("com.android.systemui");
        return found;
    }

    private boolean allowed(String permission) {
        return checkCallingOrSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /** The same list without Shizuku, once DUMP and usage stats are granted with "pm grant". */
    private Set<String> backgroundAppsByDump() throws Exception {
        if (!allowed("android.permission.DUMP") || !allowed("android.permission.PACKAGE_USAGE_STATS"))
            throw new Exception("not allowed");
        RunningApps apps = new RunningApps();
        dumpsys("processes", apps.processes);
        if (apps.noProcesses()) throw new Exception("no processes listed");
        dumpsys("activities", apps.activities);
        dumpsys("recents", apps.tasks);
        return others(apps.found());
    }

    private static void dumpsys(String what, RunningApps.Lines out) throws Exception {
        java.lang.Process p = new ProcessBuilder("/system/bin/dumpsys", "activity", what)
                .redirectErrorStream(true).start();
        try {
            read(p.getInputStream(), out);
            p.waitFor();
        } finally {
            p.destroy();
        }
    }

    @SuppressWarnings("deprecation")
    private boolean usageAccess() {
        int mode = ((AppOpsManager) getSystemService(APP_OPS_SERVICE))
                .checkOpNoThrow("android:get_usage_stats", android.os.Process.myUid(), getPackageName());
        return mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT
                && allowed("android.permission.PACKAGE_USAGE_STATS");
    }

    /**
     * With only "Usage access" (no PC needed): apps opened since the restart and not force
     * stopped since. Android may have closed some of them; an app can't tell.
     */
    @SuppressWarnings("deprecation")
    private Set<String> recentlyUsed() throws Exception {
        if (!usageAccess()) throw new Exception("not allowed");
        long now = System.currentTimeMillis();
        android.app.usage.UsageEvents events = ((android.app.usage.UsageStatsManager)
                getSystemService("usagestats")).queryEvents(now - SystemClock.elapsedRealtime(), now);
        List<String> order = new ArrayList<String>();
        android.app.usage.UsageEvents.Event event = new android.app.usage.UsageEvents.Event();
        while (events != null && events.getNextEvent(event))
            if (event.getEventType() == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND) {
                order.remove(event.getPackageName());
                order.add(0, event.getPackageName());          /* newest first */
            }
        Set<String> out = new LinkedHashSet<String>();
        for (String pkg : order)
            try {
                if ((getPackageManager().getApplicationInfo(pkg, 0).flags
                        & ApplicationInfo.FLAG_STOPPED) == 0
                        && !pkg.equals(getPackageName()) && !pkg.equals("com.android.systemui"))
                    out.add(pkg);
            } catch (PackageManager.NameNotFoundException gone) { /* uninstalled */ }
        return out;
    }

    /** Android 5 and 6 still let an app see other processes, so no Shizuku or root is needed. */
    private Set<String> runningWithoutShell() {
        Set<String> out = new LinkedHashSet<String>();
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> processes = am.getRunningAppProcesses();
        if (processes != null)             /* most recently used first */
            for (ActivityManager.RunningAppProcessInfo p : processes)
                if (p.pkgList != null)
                    for (String pkg : p.pkgList)
                        if (!pkg.equals(getPackageName()) && !pkg.equals("com.android.systemui"))
                            out.add(pkg);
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
                    String how = "shell";
                    try {
                        found = backgroundApps();
                    } catch (Exception noShell) {
                        try {
                            how = "dumpsys";
                            found = backgroundAppsByDump();
                        } catch (Exception noDump) {
                            if (Build.VERSION.SDK_INT >= 24) {
                                how = "usage";
                                found = recentlyUsed();
                            } else {
                                how = "processes";
                                found = runningWithoutShell();
                            }
                        }
                    }
                    android.util.Log.i("AppDrawer", "dock list via " + how + ": " + found.size());
                    recentOnly = how.equals("usage");
                    int rev = getSharedPreferences("dock", MODE_PRIVATE).getInt("icon_rev", 0);
                    if (rev != iconRev) { cache.clear(); iconRev = rev; }
                    for (String pkg : found) {
                        try {
                        App a = cache.get(pkg);
                        if (a == null) {
                            if (pm.getLaunchIntentForPackage(pkg) == null) continue;
                            a = new App();
                            a.pkg = pkg;
                            a.name = IconCache.label(DockService.this, pkg, "", null);
                            a.icon = Icons.raw(DockService.this, pkg, 48);
                            cache.put(pkg, a);
                        }
                        apps.add(a);
                        } catch (Exception gone) { /* uninstalled meanwhile: skip it */ }
                    }
                    cache.keySet().retainAll(found);   /* forget apps that are gone */
                    if (IconCache.opened()) System.gc();
                } catch (Exception e) {
                    problem = ALLOW;
                }
                final String message = problem;
                ui.post(new Runnable() {
                    public void run() {
                        boolean same = apps.equals(running) && message.equals(note);
                        running = apps;
                        note = message;
                        if (!same) fill();
                        busy = false;
                        /* closed before the list arrived: don't hold on to it */
                        if (panel == null && getSharedPreferences("dock", MODE_PRIVATE)
                                .getBoolean("unload", true)) dropIcons();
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
                    v.animate().alpha(0.2f).setDuration(HOLD_MS).start();   /* fades while held */
                    ui.postDelayed(close, HOLD_MS);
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

    private void appInfo(App app) {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + app.pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void forceStop(final App app) {
        if (Calls.handledBy(this, app.pkg)) {
            closePanel();
            appInfo(app);
            Toast.makeText(this, app.name + " can receive calls or messages, so the dock won\u2019t "
                    + "close it", Toast.LENGTH_LONG).show();
            return;
        }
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
                            appInfo(app);
                        }
                        Toast.makeText(DockService.this, done ? "Closed " + app.name
                                : "Tap Force stop to close " + app.name, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }
}
