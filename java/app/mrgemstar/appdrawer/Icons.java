package app.mrgemstar.appdrawer;

import android.content.Context;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;

/** The app's own icon artwork, without the squircle mask, no bigger than it is shown. */
final class Icons {
    static Drawable raw(Context c, String pkg, int dp) throws PackageManager.NameNotFoundException {
        int size = Math.round(dp * c.getResources().getDisplayMetrics().density);
        Bitmap saved = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        if (IconCache.load(c, pkg, "", saved)) return new BitmapDrawable(c.getResources(), saved);
        saved.recycle();                    /* not saved yet: free it before drawing */
        BitmapDrawable d = (BitmapDrawable) plain(c, pkg, dp);
        IconStyle.apply(c, pkg, d.getBitmap());
        IconCache.save(c, pkg, "", d.getBitmap());
        return d;
    }

    static Drawable plain(Context c, String pkg, int dp) throws PackageManager.NameNotFoundException {
        PackageManager pm = c.getPackageManager();
        ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
        Drawable d = null;
        try {
            if (info.icon != 0) d = pm.getResourcesForApplication(info).getDrawable(info.icon, null);
        } catch (RuntimeException missing) { /* fall back below */ }
        if (d == null) d = pm.getApplicationIcon(info);

        return shrink(c, d, dp);
    }

    /** One launcher entry's own icon (an app can have several), shaped like the home screen's. */
    static Drawable activity(Context c, ResolveInfo ri, int dp) {
        PackageManager pm = c.getPackageManager();
        Drawable d = null;
        try {
            int id = ri.activityInfo.getIconResource();
            if (id != 0) d = pm.getResourcesForApplication(ri.activityInfo.applicationInfo)
                    .getDrawable(id, null);
        } catch (PackageManager.NameNotFoundException gone) { /* fall back below */
        } catch (RuntimeException missing) { /* fall back below */ }
        if (d == null) d = ri.loadIcon(pm);
        BitmapDrawable out = shrink(c, d, dp);
        IconStyle.apply(c, ri.activityInfo.packageName, out.getBitmap());
        return out;
    }

    private static BitmapDrawable shrink(Context c, Drawable d, int dp) {
        /* copy into a small bitmap so the app's full-size artwork can be collected */
        int size = Math.round(dp * c.getResources().getDisplayMetrics().density);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        if (Build.VERSION.SDK_INT >= 26 && d instanceof AdaptiveIconDrawable) {
            /* both layers into a square; the middle 2/3 is the visible part */
            AdaptiveIconDrawable a = (AdaptiveIconDrawable) d;
            int extra = size / 4;
            for (Drawable layer : new Drawable[] {a.getBackground(), a.getForeground()}) {
                if (layer == null) continue;
                layer.setBounds(-extra, -extra, size + extra, size + extra);
                layer.draw(canvas);
            }
        } else {
            int w = d.getIntrinsicWidth(), h = d.getIntrinsicHeight(), side = Math.max(w, h);
            int dw = side > 0 && w > 0 ? size * w / side : size;    /* keep the shape */
            int dh = side > 0 && h > 0 ? size * h / side : size;
            d.setBounds((size - dw) / 2, (size - dh) / 2, (size + dw) / 2, (size + dh) / 2);
            d.draw(canvas);
        }
        return new BitmapDrawable(c.getResources(), bitmap);
    }
}
