package app.mrgemstar.appdrawer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** A *#*#code#*#* typed on the phone's keypad. Ours only if it is the chosen one. */
public final class SecretCode extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String code = i.getData() == null ? null : i.getData().getHost();
        String chosen = c.getSharedPreferences("dock", Context.MODE_PRIVATE).getString("secret", "");
        if (chosen.length() > 0 && chosen.equals(code) && Hidden.seca(c))
            c.startActivity(new Intent(c, Secret.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
}
