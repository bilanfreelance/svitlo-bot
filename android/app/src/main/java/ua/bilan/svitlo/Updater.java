package ua.bilan.svitlo;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZonedDateTime;

/** Завантаження графіка, сповіщення і розклад перевірок. */
final class Updater {
    // API GitHub віддає файл без кешу; raw - запасний варіант (кешується до 5 хвилин).
    static final String URL_API =
            "https://api.github.com/repos/bilanfreelance/svitlo-bot/contents/schedule.json?ref=main";
    static final String URL_JSON =
            "https://raw.githubusercontent.com/bilanfreelance/svitlo-bot/main/schedule.json";

    static final String CH_STATUS = "status";
    static final String CH_ALERT = "alerts";
    static final int ID_STATUS = 1, ID_ALERT = 2, ID_MORNING = 3;
    static final int MORNING_HOUR = 7;
    private static final int JOB_ID = 42;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("svitlo", Context.MODE_PRIVATE);
    }

    static String queue(Context c) { return prefs(c).getString("queue", "1.2"); }
    static boolean ongoingOn(Context c) { return prefs(c).getBoolean("ongoing", true); }
    static boolean morningOn(Context c) { return prefs(c).getBoolean("morning", true); }
    static boolean changeOn(Context c) { return prefs(c).getBoolean("change", true); }

    // ---------- мережа ----------

    /** true, якщо вдалося завантажити свіжий файл. */
    static boolean fetch(Context c) {
        return fetchFrom(c, URL_API, true) || fetchFrom(c, URL_JSON + "?t=" + System.currentTimeMillis(), false);
    }

    private static boolean fetchFrom(Context c, String url, boolean api) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            if (api) con.setRequestProperty("Accept", "application/vnd.github.raw+json");
            con.setRequestProperty("User-Agent", "svitlo-android");
            con.setRequestProperty("Cache-Control", "no-cache");
            con.setConnectTimeout(15000);
            con.setReadTimeout(15000);
            con.setUseCaches(false);
            if (con.getResponseCode() != 200) return false;
            InputStream in = con.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
            new Schedule(json); // перевірка, що файл правильний
            prefs(c).edit().putString("json", json)
                    .putLong("fetched", System.currentTimeMillis()).apply();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    static Schedule cached(Context c) {
        String json = prefs(c).getString("json", null);
        if (json == null) return null;
        try { return new Schedule(json); } catch (Exception e) { return null; }
    }

    // ---------- головна дія ----------

    /** Завантажити графік і оновити всі сповіщення. Викликати не з головного потоку. */
    static boolean runAll(Context c) {
        boolean ok = fetch(c);
        Schedule s = cached(c);
        if (s != null) {
            checkChanges(c, s);
            checkMorning(c, s);
        }
        refreshStatus(c);
        return ok;
    }

    private static void checkChanges(Context c, Schedule s) {
        ZonedDateTime t = Schedule.now();
        String q = queue(c);
        LocalDate[] dates = {t.toLocalDate(), t.toLocalDate().plusDays(1)};
        SharedPreferences p = prefs(c);
        boolean changed = false;
        SharedPreferences.Editor e = p.edit();
        for (LocalDate d : dates) {
            String key = "fp_" + q + "_" + d;
            String nw = Schedule.fingerprint(s.day(d, q));
            boolean had = p.contains(key);
            String old = p.getString(key, null);
            if (had && nw != null && !nw.equals(old)) changed = true;
            if (nw != null || !had) e.putString(key, nw);
        }
        e.apply();
        if (changed && changeOn(c)) {
            notifyAlert(c, ID_ALERT, "🔔 Графік змінився · черга " + q, summary(s, q, t));
        }
    }

    private static void checkMorning(Context c, Schedule s) {
        ZonedDateTime t = Schedule.now();
        String today = t.toLocalDate().toString();
        if (!morningOn(c) || t.getHour() < MORNING_HOUR || t.getHour() >= MORNING_HOUR + 3) return;
        if (today.equals(prefs(c).getString("morning_done", ""))) return;
        prefs(c).edit().putString("morning_done", today).apply();
        String q = queue(c);
        notifyAlert(c, ID_MORNING, "☀️ Графік на сьогодні · черга " + q, summary(s, q, t));
    }

    static String summary(Schedule s, String q, ZonedDateTime t) {
        Schedule.Day today = s.day(t.toLocalDate(), q);
        Schedule.Day tom = s.day(t.toLocalDate().plusDays(1), q);
        return Schedule.nowLine(today, t) + "\n"
                + "Сьогодні: " + Schedule.shortLine(today) + "\n"
                + "Завтра: " + Schedule.shortLine(tom);
    }

    /** Постійне сповіщення в шторці (без мережі, лише перерахунок). */
    static void refreshStatus(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        ensureChannels(c);
        if (!ongoingOn(c)) {
            nm.cancel(ID_STATUS);
            return;
        }
        ZonedDateTime t = Schedule.now();
        String q = queue(c);
        Schedule s = cached(c);
        String title, text, big;
        if (s == null) {
            title = "⚡ Черга " + q;
            text = "Графік ще не завантажено";
            big = text;
        } else {
            Schedule.Day today = s.day(t.toLocalDate(), q);
            Schedule.Day tom = s.day(t.toLocalDate().plusDays(1), q);
            title = Schedule.nowLine(today, t);
            text = "Сьогодні: " + Schedule.shortLine(today);
            big = text + "\nЗавтра: " + Schedule.shortLine(tom);
        }
        Notification n = new Notification.Builder(c, CH_STATUS)
                .setSmallIcon(R.drawable.ic_bolt)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(big))
                .setSubText("черга " + q)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(openApp(c))
                .build();
        nm.notify(ID_STATUS, n);
        scheduleTick(c, s, t);
    }

    private static void notifyAlert(Context c, int id, String title, String text) {
        ensureChannels(c);
        Notification n = new Notification.Builder(c, CH_ALERT)
                .setSmallIcon(R.drawable.ic_bolt)
                .setContentTitle(title)
                .setContentText(text.split("\n")[0])
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp(c))
                .build();
        c.getSystemService(NotificationManager.class).notify(id, n);
    }

    private static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE);
    }

    static void ensureChannels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel st = new NotificationChannel(CH_STATUS, "Графік у шторці",
                NotificationManager.IMPORTANCE_LOW);
        st.setShowBadge(false);
        nm.createNotificationChannel(st);
        nm.createNotificationChannel(new NotificationChannel(CH_ALERT, "Ранок і зміни графіка",
                NotificationManager.IMPORTANCE_HIGH));
    }

    // ---------- розклад ----------

    /** Перевірка мережі кожні 15 хвилин (мінімум Android), переживає перезавантаження. */
    static void schedulePeriodic(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js.getPendingJob(JOB_ID) != null) return;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, UpdateJob.class))
                .setPeriodic(15 * 60 * 1000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build();
        js.schedule(job);
    }

    /** Оновити текст у шторці на найближчій межі (початок/кінець відключення). */
    private static void scheduleTick(Context c, Schedule s, ZonedDateTime t) {
        if (s == null) return;
        int cur = Schedule.slotNow(t);
        int next = 48; // північ
        for (int[] sp : s.day(t.toLocalDate(), queue(c)).spansOrEmpty()) {
            if (sp[0] > cur && sp[0] < next) next = sp[0];
            if (sp[1] > cur && sp[1] < next) next = sp[1];
        }
        ZonedDateTime at = t.toLocalDate().atStartOfDay(Schedule.KYIV).plusMinutes(next * 30L).plusSeconds(5);
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(c, 1, new Intent(c, TickReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toInstant().toEpochMilli(), pi);
    }
}
