package app.mrgemstar.appdrawer;

import android.content.*;
import android.content.pm.ResolveInfo;
import android.graphics.*;
import java.io.File;

/** Shape, zoom and position of icons. Key "*" is for all apps; a package overrides it. */
public final class IconStyle {
    static final String[] NAMES = {"Original", "Square", "Circle", "Squircle", "Star", "Custom"};

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("icons", 0); }

    static int get(Context c, String key, String what, int def) {
        SharedPreferences p = prefs(c);
        return p.getInt(key + ":" + what, p.getInt("*:" + what, def));
    }

    static File mask(Context c, String key) { return new File(c.getFilesDir(), "mask_" + key); }

    /** Tells the launcher and dock to redraw their icons. */
    static void changed(Context c) {
        SharedPreferences p = c.getSharedPreferences("dock", 0);
        p.edit().putInt("icon_rev", p.getInt("icon_rev", 0) + 1).apply();
    }

    /** Called by the launcher's native loader. */
    public static void style(Context c, ResolveInfo ri, Bitmap icon) {
        apply(c, ri.activityInfo.packageName, icon);
    }

    /** Restyles the bitmap in place. Temporaries are freed at once; nothing is cached. */
    static void apply(Context c, String key, Bitmap icon) {
        if (!c.getSharedPreferences("dock", 0).getBoolean("icons_on", false)) return;
        int shape = get(c, key, "shape", 0), zoom = get(c, key, "zoom", 100);
        int dx = get(c, key, "dx", 0), dy = get(c, key, "dy", 0);
        if (shape == 0 && zoom == 100 && dx == 0 && dy == 0) return;
        int w = icon.getWidth();
        Bitmap copy = icon.copy(Bitmap.Config.ARGB_8888, false);
        icon.eraseColor(0);
        Canvas canvas = new Canvas(icon);
        Matrix m = new Matrix();
        m.setScale(zoom / 100f, zoom / 100f, w / 2f, w / 2f);
        m.postTranslate(dx * w / 100f, dy * w / 100f);
        canvas.drawBitmap(copy, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        copy.recycle();
        if (shape == 0) return;
        File own = mask(c, key);
        Bitmap cut = shape == 5
                ? BitmapFactory.decodeFile((own.exists() ? own : mask(c, "*")).getPath())
                : shape(shape, get(c, key, "smooth", 70), w);
        if (cut == null) return;                       /* custom, but nothing imported */
        Paint keep = new Paint(Paint.FILTER_BITMAP_FLAG);
        keep.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        canvas.drawBitmap(cut, null, new Rect(0, 0, w, w), keep);
        cut.recycle();
    }

    static Bitmap shape(int shape, int smooth, int w) {
        Bitmap b = Bitmap.createBitmap(w, w, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(-1);
        float h = w / 2f;
        Path path = new Path();
        if (shape == 2) {
            path.addCircle(h, h, h, Path.Direction.CW);
        } else if (shape == 3) {                        /* superellipse: 100 = roundest */
            double power = 2 / (12 - smooth * 0.1);
            for (int i = 0; i < 180; i++) {
                double a = i * Math.PI / 90, cos = Math.cos(a), sin = Math.sin(a);
                float x = h + (float) (h * Math.signum(cos) * Math.pow(Math.abs(cos), power));
                float y = h + (float) (h * Math.signum(sin) * Math.pow(Math.abs(sin), power));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
        } else if (shape == 4) {
            float r = w / 1.902f, cy = h + r * 0.095f;
            for (int i = 0; i < 10; i++) {
                double a = i * Math.PI / 5 - Math.PI / 2;
                float d = i % 2 == 0 ? r : r * 0.382f;
                float x = h + (float) (d * Math.cos(a)), y = cy + (float) (d * Math.sin(a));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
        } else {
            path.addRect(0, 0, w, w, Path.Direction.CW);
        }
        path.close();
        canvas.drawPath(path, p);
        return b;
    }
}
