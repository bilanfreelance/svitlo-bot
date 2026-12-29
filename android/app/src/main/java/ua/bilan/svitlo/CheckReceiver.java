package ua.bilan.svitlo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/**
 * Будильник кожні 5 хвилин. Сама перевірка йде в постійній службі: застосунок зі службою
 * на екрані система вважає «активним» і не відрізає йому інтернет, коли екран вимкнений.
 */
public class CheckReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final Context c = context.getApplicationContext();
        String src = intent.getStringExtra("src");
        final String source = src == null ? "будильник" : src;
        try {
            c.startForegroundService(new Intent(c, StatusService.class)
                    .setAction(StatusService.ACTION_CHECK).putExtra("src", source));
            return;
        } catch (Exception ignored) { } // службу запустити не дали - перевіряємо тут
        final PendingResult r = goAsync();
        PowerManager pm = c.getSystemService(PowerManager.class);
        final PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "svitlo:check");
        wl.acquire(4 * 60 * 1000L);
        new Thread(() -> {
            try { Updater.runAll(c, false, source); }
            finally {
                if (wl.isHeld()) wl.release();
                r.finish();
            }
        }).start();
    }
}
