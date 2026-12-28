package ua.bilan.svitlo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** На початку і в кінці відключення оновлює текст у шторці. */
public class TickReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Updater.refreshStatus(context);
    }
}
