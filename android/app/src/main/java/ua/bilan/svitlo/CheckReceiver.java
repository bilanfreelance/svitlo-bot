package ua.bilan.svitlo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/** Будильник кожні 5 хвилин: перевірити графік, навіть коли екран вимкнений. */
public class CheckReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final Context c = context.getApplicationContext();
        final PendingResult r = goAsync();
        PowerManager pm = c.getSystemService(PowerManager.class);
        final PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "svitlo:check");
        wl.acquire(2 * 60 * 1000L);
        new Thread(() -> {
            String src = intent.getStringExtra("src");
            try { Updater.runAll(c, false, src == null ? "будильник" : src); }
            finally {
                if (wl.isHeld()) wl.release();
                r.finish();
            }
        }).start();
    }
}
