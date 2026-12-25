package app.mrgemstar.appdrawer;

import android.app.AlertDialog;
import android.content.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;

/** Slider and keypad for the width of each edge scroll strip, in pixels. */
final class EdgeControls extends LinearLayout {
    private static final int MIN = 1, MAX = 400;
    private final SharedPreferences prefs;
    private final TextView value, percent;
    private final SeekBar bar;
    private int px;

    EdgeControls(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setPadding(dp(16), 0, dp(16), dp(24));
        prefs = c.getSharedPreferences("dock", Context.MODE_PRIVATE);
        /* until one is chosen, the launcher uses 32dp */
        px = clamp(prefs.getInt("edge_px", (int) (32 * c.getResources().getDisplayMetrics().density)));

        LinearLayout line = new LinearLayout(c);
        line.setGravity(Gravity.CENTER);
        value = text("", 20);
        value.setPaintFlags(value.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        value.setOnClickListener(new OnClickListener() {
            public void onClick(View v) { keypad(); }
        });
        percent = text("", 16);
        percent.setTextColor(0xff999999);
        line.addView(value);
        line.addView(percent);
        addView(line, new LayoutParams(-1, -2));

        bar = new SeekBar(c);
        bar.setMax(MAX - MIN);
        bar.setPadding(dp(16), dp(12), dp(16), dp(12));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (fromUser) set(progress + MIN);
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        addView(bar, new LayoutParams(-1, -2));
        bar.setProgress(px - MIN);
        show();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private static int clamp(int v) { return Math.max(MIN, Math.min(MAX, v)); }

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
        prefs.edit().putInt("edge_px", px).apply();
        show();
    }

    /** The percentage is one strip's share of the screen width. */
    private void show() {
        value.setText(px + " px");
        percent.setText(String.format(Locale.US, "/ %.2f%%",
                px * 100f / getResources().getDisplayMetrics().widthPixels));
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
            final String key = keys[i];
            Button b = new Button(getContext());
            b.setText(key);
            b.setTextSize(20);
            b.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (key.equals("C")) typed.setLength(0);
                    else if (key.equals("\u232b")) {
                        if (typed.length() > 0) typed.setLength(typed.length() - 1);
                    } else if (typed.length() < 3) typed.append(key);
                    entry.setText((typed.length() == 0 ? "0" : typed.toString()) + " px");
                }
            });
            row.addView(b, new LayoutParams(0, -2, 1f));
        }
        ScrollView scroll = new ScrollView(getContext());     /* for landscape */
        scroll.addView(pad);
        new AlertDialog.Builder(getContext(), DockSettings.dialogTheme())
                .setTitle("Size in px (" + MIN + " to " + MAX + ")")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (typed.length() == 0) return;          /* unchanged */
                        set(Integer.parseInt(typed.toString()));  /* 0 and 401+ are clamped */
                        bar.setProgress(px - MIN);
                    }
                }).show();
    }
}
