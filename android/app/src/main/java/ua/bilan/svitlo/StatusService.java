package ua.bilan.svitlo;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Постійна служба: тримає сповіщення в шторці і сама перевіряє графік кожні 5 хвилин.
 * Будильник (CheckReceiver) будить телефон, коли він спить; ця служба - коли він не спить.
 */
public class StatusService extends Service {
    private static final long EVERY = Updater.EVERY_MIN * 60 * 1000L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean started;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            final PowerManager.WakeLock wl = getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "svitlo:service");
            wl.acquire(2 * 60 * 1000L);
            new Thread(() -> {
                try { Updater.runAll(getApplicationContext(), false, "служба"); }
                finally { if (wl.isHeld()) wl.release(); }
            }).start();
            handler.postDelayed(this, EVERY);
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Updater.ongoingOn(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(Updater.ID_STATUS, Updater.statusNotification(this),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(Updater.ID_STATUS, Updater.statusNotification(this));
        }
        if (!started) {
            started = true;
            handler.postDelayed(tick, EVERY);
        }
        Updater.scheduleNextCheck(this);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
