package app.mrgemstar.appdrawer;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.net.Uri;
import android.provider.Settings;
import android.os.*;
import android.view.*;
import android.widget.TextView;
import java.util.Locale;

/**
 * Small readout in the top-left corner: the memory (PSS) of App Drawer's own process, which
 * holds the launcher, the Smart Dock and this counter. Only created while the option is on.
 */
final class MemoryCounter {
    /* Android 12+ drops touches under another app's overlay if it is more opaque than this */
    private static final float MAX_PASS_THROUGH = 0.8f;

    final boolean gpu;
    private final Context context;
    private final WindowManager wm;
    private final TextView view;
    private final WindowManager.LayoutParams at;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("memory-counter",
            android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final Handler worker;                       /* reading PSS takes a few ms */
    private volatile int everyMs = 1000;
    private boolean removed;
    private volatile boolean showMemory, showFps, showKeyboard, atHome;
    private int lastFrames, fps;
    private long lastAt;

    private final Runnable measure = new Runnable() {
        public void run() {
            PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (power.isInteractive()) {                /* nothing to show with the screen off */
                StringBuilder out = new StringBuilder();
                int theirs = showKeyboard ? keyboardKb() : -1;
                if (showMemory) {
                    Debug.MemoryInfo info = new Debug.MemoryInfo();
                    Debug.getMemoryInfo(info);
                    float ours = info.getTotalPss() / 1024f;
                    out.append(theirs < 0 ? String.format(Locale.US, "%.1f MB", ours)
                            /* L: App Drawer, K: GemBoard */
                            : String.format(Locale.US, "%.1fMB (L)   + %.1fMB (K)",
                                    ours, theirs / 1024f));
                } else if (theirs >= 0) {
                    out.append(String.format(Locale.US, "%.1f MB", theirs / 1024f));
                }
                if (showFps) {
                    long now = SystemClock.uptimeMillis(), passed = now - lastAt;
                    if (passed >= everyMs / 2) {       /* too short a sample: keep the last */
                        int frames = Fps.frames;
                        fps = (int) ((frames - lastFrames) * 1000L / passed);
                        lastFrames = frames;
                        lastAt = now;
                    }
                    if (out.length() > 0) out.append('\n');
                    out.append(atHome ? fps : 0).append(" FPS");
                }
                final String text = out.toString();
                ui.post(new Runnable() {
                    public void run() {
                        if (removed) return;
                        view.setText(text);
                        view.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
                    }
                });
            }
            worker.postDelayed(this, everyMs);
        }
    };

    /**
     * GemBoard's own memory in KB, or -1. It is only asked while it is the chosen keyboard,
     * so that counting it never starts it up.
     */
    private int keyboardKb() {
        String chosen = Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.DEFAULT_INPUT_METHOD);
        if (chosen == null || !chosen.startsWith("app.mrgemstar.keys/")) return -1;
        try {
            Bundle answer = context.getContentResolver().call(
                    Uri.parse("content://app.mrgemstar.keys.layout"), "memory", null, null);
            return answer == null ? -1 : answer.getInt("kb", -1);
        } catch (RuntimeException missing) {
            return -1;
        }
    }

    MemoryCounter(Context c, int windowType, boolean useGpu) {
        context = c;
        gpu = useGpu;
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        view = new TextView(c);
        view.setTypeface(Typeface.createFromAsset(c.getAssets(), "repet___.ttf"));
        view.setTextSize(11);
        view.setTextColor(0xffffffff);
        view.setIncludeFontPadding(true);
        int side = (int) (3 * c.getResources().getDisplayMetrics().density);
        view.setPadding(side, 0, side, 0);
        view.setText("");
        /* never takes focus or touches: taps go to whatever is underneath */
        at = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | (gpu ? WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED : 0),
                PixelFormat.TRANSLUCENT);
        at.gravity = Gravity.LEFT | Gravity.TOP;        /* just below the status bar */
        background(false);
        wm.addView(view, at);
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    /** (Re)start with a new interval, and the look for home screen or another app. */
    void update(int ms, boolean home, boolean memory, boolean frames, boolean keyboard) {
        showMemory = memory;
        showFps = frames;
        showKeyboard = keyboard;
        atHome = home;
        everyMs = ms;
        background(home);
        wm.updateViewLayout(view, at);
        worker.removeCallbacks(measure);
        worker.post(measure);
    }

    /** Solid black at home. Over apps the black is 50% as seen on screen. */
    private void background(boolean home) {
        boolean limited = !home && Build.VERSION.SDK_INT >= 31;
        at.alpha = limited ? MAX_PASS_THROUGH : 1f;
        float black = home ? 1f : 0.5f / at.alpha;
        view.setBackgroundColor((int) (black * 255) << 24);
    }

    void remove() {
        removed = true;
        worker.removeCallbacks(measure);
        thread.quit();
        wm.removeView(view);
    }
}
