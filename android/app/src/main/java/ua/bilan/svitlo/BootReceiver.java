package ua.bilan.svitlo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Після перезавантаження телефона або оновлення застосунку знову запускає перевірки. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final Context c = context.getApplicationContext();
        Updater.schedulePeriodic(c);
        Updater.startService(c);
        final PendingResult r = goAsync();
        new Thread(() -> {
            try { Updater.runAll(c, false, "після перезапуску"); } finally { r.finish(); }
        }).start();
    }
}
