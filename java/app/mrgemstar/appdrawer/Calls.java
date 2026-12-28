package app.mrgemstar.appdrawer;

import android.content.*;
import android.content.pm.*;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Telephony;
import android.telecom.TelecomManager;

/** So that nothing here gets in the way of a phone call. Neither check needs a permission. */
final class Calls {
    /** Ringing or talking, by phone or by an app such as WhatsApp. */
    static boolean active(Context c) {
        return ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).getMode()
                != AudioManager.MODE_NORMAL;
    }

    /** Apps that calls and messages arrive through. The dock never force-stops these. */
    static boolean handledBy(Context c, String pkg) {
        if (pkg.equals("com.android.phone") || pkg.equals("com.android.server.telecom")
                || pkg.equals("com.google.android.gms")) return true;       /* gms: push */
        PackageManager pm = c.getPackageManager();
        ResolveInfo dial = pm.resolveActivity(
                new Intent(Intent.ACTION_DIAL, Uri.parse("tel:1")), PackageManager.MATCH_DEFAULT_ONLY);
        if (dial != null && pkg.equals(dial.activityInfo.packageName)) return true;
        TelecomManager telecom = (TelecomManager) c.getSystemService(Context.TELECOM_SERVICE);
        if (Build.VERSION.SDK_INT >= 23 && pkg.equals(telecom.getDefaultDialerPackage())) return true;
        if (Build.VERSION.SDK_INT >= 29 && pkg.equals(telecom.getSystemDialerPackage())) return true;
        if (pkg.equals(Telephony.Sms.getDefaultSmsPackage(c))) return true;
        try {
            PackageInfo info = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
            if (info.applicationInfo.uid % 100000 == 1001) return true;     /* the radio user */
            if (info.requestedPermissions != null)
                for (String p : info.requestedPermissions)
                    if (p.equals("android.permission.MANAGE_OWN_CALLS")) return true;
        } catch (PackageManager.NameNotFoundException gone) { /* nothing to protect */ }
        return false;
    }
}
