package app.mrgemstar.appdrawer;

import android.content.Context;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.*;

/** The app's own icon artwork, without the system's squircle mask. */
final class Icons {
    static Drawable raw(Context c, String pkg) throws PackageManager.NameNotFoundException {
        PackageManager pm = c.getPackageManager();
        ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
        Drawable d = null;
        try {
            if (info.icon != 0) d = pm.getResourcesForApplication(info)
                    .getDrawable(info.icon, null);
        } catch (RuntimeException missing) { /* fall back below */ }
        if (d == null) return pm.getApplicationIcon(info);
        if (!(d instanceof AdaptiveIconDrawable)) return d;

        /* adaptive icons: draw both layers into a square; the middle 2/3 is the visible part */
        AdaptiveIconDrawable a = (AdaptiveIconDrawable) d;
        int size = 192, extra = size / 4;
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        for (Drawable layer : new Drawable[] {a.getBackground(), a.getForeground()}) {
            if (layer == null) continue;
            layer.setBounds(-extra, -extra, size + extra, size + extra);
            layer.draw(canvas);
        }
        return new BitmapDrawable(c.getResources(), bitmap);
    }
}
