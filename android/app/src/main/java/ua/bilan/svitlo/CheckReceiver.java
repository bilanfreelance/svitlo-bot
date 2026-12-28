package ua.bilan.svitlo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Будильник кожні 5 хвилин: перевірити графік. */
public class CheckReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final Context c = context.getApplicationContext();
        final PendingResult r = goAsync();
        new Thread(() -> {
            try { Updater.runAll(c, false); } finally { r.finish(); }
        }).start();
    }
}
