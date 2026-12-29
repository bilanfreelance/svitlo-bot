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
 * Постійна служба: тримає графік у шторці і виконує перевірки, які запускає будильник.
 * Поки служба працює, система не відрізає застосунку інтернет при вимкненому екрані.
 */
public class StatusService extends Service {
    static final String ACTION_CHECK = "ua.bilan.svitlo.CHECK";
    private static final long EVERY = Updater.EVERY_MIN * 60 * 1000L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean started;
    private int running;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            check("служба");
            handler.postDelayed(this, EVERY);
        }
    };

    private void check(final String source) {
        final PowerManager.WakeLock wl = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "svitlo:service");
        wl.acquire(4 * 60 * 1000L);
        running++;
        new Thread(() -> {
            try { Updater.runAll(getApplicationContext(), false, source); }
            finally {
                if (wl.isHeld()) wl.release();
                handler.post(() -> {
                    running--;
                    // якщо графік у шторці вимкнений, служба потрібна лише на час перевірки
                    if (running == 0 && !Updater.ongoingOn(this)) stopSelf();
                });
            }
        }).start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // показати сповіщення треба одразу, інакше Android закриє службу
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(Updater.ID_STATUS, Updater.statusNotification(this),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(Updater.ID_STATUS, Updater.statusNotification(this));
        }
        boolean isCheck = intent != null && ACTION_CHECK.equals(intent.getAction());
        if (isCheck) {
            String src = intent.getStringExtra("src");
            check(src == null ? "будильник" : src);
        } else if (!Updater.ongoingOn(this)) {
            if (running == 0) stopSelf();
            return START_NOT_STICKY;
        }
        if (Updater.ongoingOn(this) && !started) {
            started = true;
            handler.postDelayed(tick, EVERY);
        }
        if (!isCheck) Updater.scheduleNextCheck(this);
        return Updater.ongoingOn(this) ? START_STICKY : START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
