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
        Updater.scheduleNextCheck(c);
        try {
            c.startForegroundService(new Intent(c, StatusService.class)
                    .setAction(StatusService.ACTION_CHECK).putExtra("src", "після перезапуску"));
        } catch (Exception ignored) { } // будильник уже стоїть, перевірка буде за 5 хв
    }
}
