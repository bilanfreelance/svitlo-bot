package ua.bilan.svitlo;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Інтернет для фонової перевірки. Коли екран вимкнений, Huawei і Android вимикають Wi-Fi
 * і мережу для застосунків, тож запит до сайту «висить» і падає з SocketTimeoutException.
 * Тут ми просимо систему тримати Wi-Fi увімкненим на час перевірки і чекаємо, поки мережа з'явиться.
 */
final class Net {
    private WifiManager.WifiLock wifi;
    private ConnectivityManager.NetworkCallback cb;
    private final ConnectivityManager cm;

    private Net(Context c) { cm = c.getSystemService(ConnectivityManager.class); }

    /** Увімкнути Wi-Fi на час перевірки і дочекатися інтернету (до waitMs). */
    static Net acquire(Context c, long waitMs) {
        Net n = new Net(c);
        try {
            WifiManager wm = c.getApplicationContext().getSystemService(WifiManager.class);
            if (wm != null) {
                n.wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "svitlo:check");
                n.wifi.setReferenceCounted(false);
                n.wifi.acquire();
            }
        } catch (Exception ignored) { }
        try {
            if (!n.online()) {
                final CountDownLatch up = new CountDownLatch(1);
                n.cb = new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network network) { up.countDown(); }
                };
                // просимо будь-яку мережу з інтернетом: система підніме Wi-Fi або мобільний інтернет
                n.cm.requestNetwork(new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), n.cb);
                up.await(waitMs, TimeUnit.MILLISECONDS);
                long end = System.currentTimeMillis() + 5000; // ще трохи, поки мережа запрацює
                while (!n.online() && System.currentTimeMillis() < end) Thread.sleep(500);
            }
        } catch (Exception ignored) { }
        return n;
    }

    boolean online() {
        try {
            Network a = cm.getActiveNetwork();
            NetworkCapabilities nc = a == null ? null : cm.getNetworkCapabilities(a);
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) { return false; }
    }

    void release() {
        try { if (cb != null) cm.unregisterNetworkCallback(cb); } catch (Exception ignored) { }
        try { if (wifi != null && wifi.isHeld()) wifi.release(); } catch (Exception ignored) { }
    }
}
