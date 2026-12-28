package ua.bilan.svitlo;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Тримає сповіщення в шторці і не дає системі вимкнути застосунок. */
public class StatusService extends Service {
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
        Updater.scheduleNextCheck(this);
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
