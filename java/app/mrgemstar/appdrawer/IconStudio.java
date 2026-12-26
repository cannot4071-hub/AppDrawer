package app.mrgemstar.appdrawer;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/** The icon editor: plain controls and one live preview. */
public class IconStudio extends Activity {
    private String key = "*", title = "All apps";
    private LinearLayout page;
    private ImageView preview;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        DockSettings.useRenderer(this, "gpu_icons");
        if (b != null) { key = b.getString("key"); title = b.getString("title"); }
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(page);
        setContentView(scroll);
        show();
    }

    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putString("key", key);
        b.putString("title", title);
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private int get(String what, int def) { return IconStyle.get(this, key, what, def); }

    private void put(String what, int value) {
        IconStyle.prefs(this).edit().putInt(key + ":" + what, value).apply();
        IconStyle.changed(this);
    }

    private void text(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(-1);
        t.setTextSize(16);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(12), 0, dp(4));
        page.addView(t);
    }

    private void button(LinearLayout in, String label, final Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        in.addView(b, new LinearLayout.LayoutParams(-2, -2));
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER);
        page.addView(r);
        return r;
    }

    private void draw() {
        try {
            /* the preview for "All apps" uses our own icon */
            String pkg = key.equals("*") ? getPackageName() : key;
            preview.setImageDrawable(Icons.plain(this, pkg, 128));
            IconStyle.apply(this, key, ((BitmapDrawable) preview.getDrawable()).getBitmap());
        } catch (PackageManager.NameNotFoundException gone) { preview.setImageDrawable(null); }
    }

    private void nudge(String what, int by, int min, int max, int def) {
        put(what, Math.max(min, Math.min(max, get(what, def) + by)));
        show();
    }

    private void show() {
        page.removeAllViews();
        button(page, "Editing: " + title, new Runnable() { public void run() { chooseApp(); } });
        preview = new ImageView(this);
        page.addView(preview, new LinearLayout.LayoutParams(dp(128), dp(128)));
        draw();
        final int shape = get("shape", 0);
        button(page, "Shape: " + IconStyle.NAMES[shape], new Runnable() {
            public void run() { chooseShape(); }
        });
        if (shape == 3) squircle();
        if (shape == 5) button(page, "Import mask picture", new Runnable() {
            public void run() {
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 1);
            }
        });
        text("Zoom " + get("zoom", 100) + "%");
        LinearLayout zoom = row();
        button(zoom, "\u2212", new Runnable() { public void run() { nudge("zoom", -5, 50, 400, 100); } });
        button(zoom, "+", new Runnable() { public void run() { nudge("zoom", 5, 50, 400, 100); } });
        text("Move " + get("dx", 0) + ", " + get("dy", 0));
        LinearLayout move = row();
        String[] arrows = {"\u2190", "\u2191", "\u2193", "\u2192"};
        for (int i = 0; i < 4; i++) {
            final String axis = i == 0 || i == 3 ? "dx" : "dy";
            final int step = i < 2 ? -2 : 2;
            button(move, arrows[i], new Runnable() {
                public void run() { nudge(axis, step, -100, 100, 0); }
            });
        }
        button(page, "Center", new Runnable() {
            public void run() { put("dx", 0); put("dy", 0); show(); }
        });
        if (!key.equals("*")) button(page, "Reset this app", new Runnable() {
            public void run() { confirm("Reset " + title + "?", 1, 2, false); }
        });
        button(page, "Reset all", new Runnable() {
            public void run() { confirm("Reset every icon?", 1, 10, true); }
        });
    }

    private void squircle() {
        final TextView value = new TextView(this);
        value.setTextColor(-1);
        value.setGravity(Gravity.CENTER);
        value.setText("Smoothness " + get("smooth", 70));
        SeekBar bar = new SeekBar(this);
        bar.setMax(100);
        bar.setProgress(get("smooth", 70));
        bar.setPadding(dp(32), dp(12), dp(32), dp(12));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                put("smooth", progress);
                value.setText("Smoothness " + progress);
                draw();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { show(); }
        });
        page.addView(value);
        page.addView(DockSettings.lockable(bar, "smooth"), new LinearLayout.LayoutParams(-1, -2));
        if (key.equals("*")) return;
        final boolean own = IconStyle.prefs(this).contains(key + ":smooth");
        button(page, own ? "Smoothness: unlinked (tap to link)" : "Smoothness: linked to all (tap to unlink)",
                new Runnable() {
                    public void run() {
                        if (own) {
                            IconStyle.prefs(IconStudio.this).edit().remove(key + ":smooth").apply();
                            IconStyle.changed(IconStudio.this);
                        } else put("smooth", get("smooth", 70));
                        show();
                    }
                });
    }

    /** OK has to be pressed `times` times; Cancel at any point changes nothing. */
    private void confirm(final String what, final int press, final int times, final boolean all) {
        new AlertDialog.Builder(this, DockSettings.dialogTheme())
                .setTitle(what)
                .setMessage("Press OK to confirm (" + press + " of " + times + ")")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (press < times) confirm(what, press + 1, times, all);
                        else reset(all);
                    }
                }).show();
    }

    private void reset(boolean all) {
        SharedPreferences.Editor e = IconStyle.prefs(this).edit();
        if (all) {
            e.clear();
            for (File f : getFilesDir().listFiles())
                if (f.getName().startsWith("mask_")) f.delete();
        } else {
            for (String k : IconStyle.prefs(this).getAll().keySet())
                if (k.startsWith(key + ":")) e.remove(k);
            IconStyle.mask(this, key).delete();
        }
        e.apply();
        IconStyle.changed(this);
        show();
    }

    /** A dialog list of rows: a small picture and a name. */
    private abstract class Rows extends BaseAdapter implements DialogInterface.OnClickListener {
        final List<String> names = new ArrayList<String>();
        abstract Drawable picture(int i);
        public int getCount() { return names.size(); }
        public Object getItem(int i) { return names.get(i); }
        public long getItemId(int i) { return i; }
        public View getView(int i, View old, ViewGroup parent) {
            TextView t = old != null ? (TextView) old : new TextView(IconStudio.this);
            t.setText(names.get(i));
            t.setTextColor(-1);
            t.setTextSize(16);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(dp(20), dp(8), dp(20), dp(8));
            t.setCompoundDrawablePadding(dp(16));
            Drawable d = picture(i);
            if (d != null) d.setBounds(0, 0, dp(36), dp(36));
            t.setCompoundDrawables(d, null, null, null);
            return t;
        }
        void open(String heading) {
            AlertDialog shown = new AlertDialog.Builder(IconStudio.this, DockSettings.dialogTheme())
                    .setTitle(heading).setAdapter(this, this).show();
            DockSettings.blacken(shown);
            shown.setOnDismissListener(new DialogInterface.OnDismissListener() {
                public void onDismiss(DialogInterface d) { System.gc(); }   /* the icons' APKs */
            });
        }
    }

    private void chooseShape() {
        Rows rows = new Rows() {
            Drawable picture(int i) {
                if (i == 0 || i == 5) return null;
                return new BitmapDrawable(getResources(), IconStyle.shape(i, get("smooth", 70), dp(36)));
            }
            public void onClick(DialogInterface d, int i) { put("shape", i); show(); }
        };
        rows.names.addAll(Arrays.asList(IconStyle.NAMES));
        rows.open("Choose a shape");
    }

    private void chooseApp() {
        final PackageManager pm = getPackageManager();
        final List<ResolveInfo> apps = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        Collections.sort(apps, new ResolveInfo.DisplayNameComparator(pm));
        Rows rows = new Rows() {
            Drawable picture(int i) {       /* loaded only for rows on screen */
                if (i == 0) return null;
                try { return Icons.raw(IconStudio.this, apps.get(i - 1).activityInfo.packageName, 36); }
                catch (PackageManager.NameNotFoundException gone) { return null; }
            }
            public void onClick(DialogInterface d, int i) {
                key = i == 0 ? "*" : apps.get(i - 1).activityInfo.packageName;
                title = names.get(i);
                show();
            }
        };
        rows.names.add("All apps");
        for (ResolveInfo r : apps) rows.names.add(r.loadLabel(pm).toString());
        rows.open("Choose an app");
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            decode(data, o);
            o.inSampleSize = Math.max(1, Math.max(o.outWidth, o.outHeight) / 192);
            o.inJustDecodeBounds = false;
            Bitmap picked = decode(data, o);
            boolean alpha = picked.hasAlpha();
            OutputStream out = new FileOutputStream(IconStyle.mask(this, key));
            Bitmap.createScaledBitmap(picked, 192, 192, true).compress(Bitmap.CompressFormat.PNG, 100, out);
            out.close();
            if (!alpha) Toast.makeText(this, "That picture has no see-through parts, so it cuts nothing",
                    Toast.LENGTH_LONG).show();
            IconStyle.changed(this);
        } catch (Exception e) {
            Toast.makeText(this, "Could not read that picture", Toast.LENGTH_LONG).show();
        }
        show();
    }

    private Bitmap decode(Intent data, BitmapFactory.Options o) throws IOException {
        InputStream in = getContentResolver().openInputStream(data.getData());
        try { return BitmapFactory.decodeStream(in, null, o); }
        finally { in.close(); }
    }
}
