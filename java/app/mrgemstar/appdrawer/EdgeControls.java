package app.mrgemstar.appdrawer;

import android.app.AlertDialog;
import android.content.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;

/** Slider and keypad for one size in pixels: the edge strips, or the dock handle. */
final class EdgeControls extends LinearLayout {
    private final int min, max, full;
    private final String key;
    private final Runnable changed;
    private final SharedPreferences prefs;
    private final TextView value, percent;
    private final SeekBar bar;
    private int px;

    /** The edge scroll strips. Until a width is chosen, the launcher uses 32dp. */
    EdgeControls(Context c) {
        this(c, "edge_px", 1, 400, (int) (32 * c.getResources().getDisplayMetrics().density),
                c.getResources().getDisplayMetrics().widthPixels, null);
    }

    /** full is what 100% means; changed (may be null) runs after each new value. */
    EdgeControls(Context c, String key, int min, int max, int fallback, int full, Runnable changed) {
        super(c);
        this.key = key;
        this.min = min;
        this.max = max;
        this.full = full;
        this.changed = changed;
        setOrientation(VERTICAL);
        setPadding(dp(16), 0, dp(16), dp(24));
        prefs = c.getSharedPreferences("dock", Context.MODE_PRIVATE);
        px = clamp(prefs.getInt(key, fallback));

        LinearLayout line = new LinearLayout(c);
        line.setGravity(Gravity.CENTER);
        value = text("", 20);
        value.setPaintFlags(value.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        value.setOnClickListener(new OnClickListener() {
            public void onClick(View v) { if (bar.isEnabled()) keypad(); }   /* not locked */
        });
        percent = text("", 16);
        percent.setTextColor(0xff999999);
        line.addView(value);
        line.addView(percent);
        addView(line, new LayoutParams(-1, -2));

        bar = new SeekBar(c);
        bar.setMax(max - min);
        bar.setPadding(dp(16), dp(12), dp(16), dp(12));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (fromUser) set(progress + min);
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        addView(DockSettings.lockable(bar, key), new LayoutParams(-1, -2));
        bar.setProgress(px - min);
        show();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private int clamp(int v) { return Math.max(min, Math.min(max, v)); }

    private TextView text(String s, int size) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(-1);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(4), dp(8), dp(4), dp(8));
        return t;
    }

    private void set(int v) {
        px = clamp(v);
        prefs.edit().putInt(key, px).apply();
        show();
        if (changed != null) changed.run();
    }

    /** The percentage is this size's share of the screen (width or height). */
    private void show() {
        value.setText(px + " px");
        percent.setText(String.format(Locale.US, "/ %.2f%%",
                px * 100f / full));
    }

    private void keypad() {
        final StringBuilder typed = new StringBuilder();
        LinearLayout pad = new LinearLayout(getContext());
        pad.setOrientation(VERTICAL);
        final TextView entry = text(px + " px", 28);
        pad.addView(entry, new LayoutParams(-1, -2));
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "C", "0", "\u232b"};
        LinearLayout row = null;
        for (int i = 0; i < keys.length; i++) {
            if (i % 3 == 0) {
                row = new LinearLayout(getContext());
                pad.addView(row, new LayoutParams(-1, -2));
            }
            final String label = keys[i];
            Button b = new Button(getContext());
            b.setText(label);
            b.setTextSize(20);
            b.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (label.equals("C")) typed.setLength(0);
                    else if (label.equals("\u232b")) {
                        if (typed.length() > 0) typed.setLength(typed.length() - 1);
                    } else if (typed.length() < String.valueOf(max).length()) typed.append(label);
                    entry.setText((typed.length() == 0 ? "0" : typed.toString()) + " px");
                }
            });
            row.addView(b, new LayoutParams(0, -2, 1f));
        }
        ScrollView scroll = new ScrollView(getContext());     /* for landscape */
        scroll.addView(pad);
        new AlertDialog.Builder(getContext(), DockSettings.dialogTheme())
                .setTitle("Size in px (" + min + " to " + max + ")")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (typed.length() == 0) return;          /* unchanged */
                        set(Integer.parseInt(typed.toString()));  /* out of range is clamped */
                        bar.setProgress(px - min);
                    }
                }).show();
    }
}
