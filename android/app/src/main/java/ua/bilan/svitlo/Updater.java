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
import android.os.Build;

import java.time.LocalDate;
import java.time.ZonedDateTime;

/** Перевірка графіка, сповіщення, Telegram і розклад перевірок. */
final class Updater {
    static final String CH_STATUS = "status";
    static final String CH_ALERT = "alerts";
    static final int ID_STATUS = 1, ID_ALERT = 2, ID_MORNING = 3;
    static final int MORNING_HOUR = 7;
    static final int QUIET_TO = 5;   // з 0:00 до 5:00 не перевіряємо
    static final int EVERY_MIN = 5;
    private static final int JOB_ID = 42;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("svitlo", Context.MODE_PRIVATE);
    }

    static String queue(Context c) { return prefs(c).getString("queue", "1.2"); }
    static boolean ongoingOn(Context c) { return prefs(c).getBoolean("ongoing", true); }
    static boolean morningOn(Context c) { return prefs(c).getBoolean("morning", true); }
    static boolean changeOn(Context c) { return prefs(c).getBoolean("change", true); }

    static boolean quiet(ZonedDateTime t) { return t.getHour() < QUIET_TO; }

    static Schedule cached(Context c) {
        String json = prefs(c).getString("json", null);
        if (json == null) return null;
        try { return new Schedule(json); } catch (Exception e) { return null; }
    }

    // ---------- головна дія ----------

    /** Перевірити сайт і оновити все. manual - кнопка «Оновити» (працює і вночі). Не з головного потоку. */
    static boolean runAll(Context c, boolean manual) { return runAll(c, manual, manual ? "вручну" : "фон"); }

    private static final java.util.concurrent.locks.ReentrantLock LOCK = new java.util.concurrent.locks.ReentrantLock();

    static boolean runAll(final Context c, final boolean manual, final String source) {
        // Наступну перевірку ставимо одразу, ще до мережі: навіть якщо ця зависне чи процес уб'ють,
        // будильник уже стоїть.
        try { scheduleNextCheck(c); } catch (Exception ignored) { }
        noteGap(c, manual);
        prefs(c).edit().putLong("wake_" + source, System.currentTimeMillis()).apply(); // для діагностики
        boolean locked = false;
        try { locked = LOCK.tryLock(30, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        if (!locked) return false; // інша перевірка ще йде
        try {
            final boolean[] res = {false};
            Thread w = new Thread(() -> res[0] = doCheck(c, manual, source));
            w.start();
            try { w.join(150_000L); } catch (InterruptedException ignored) { }
            if (w.isAlive()) {
                log(c, source, "перевірка зависла, спробую знову за 5 хв");
                return false;
            }
            return res[0];
        } finally {
            LOCK.unlock();
            try { refreshStatus(c); } catch (Exception ignored) { }
        }
    }

    /** Якщо телефон довго не будив застосунок (не вночі), пишемо це в журнал, щоб було видно. */
    private static void noteGap(Context c, boolean manual) {
        try {
            SharedPreferences p = prefs(c);
            long prev = p.getLong("bg_seen", 0), now = System.currentTimeMillis();
            if (!manual) p.edit().putLong("bg_seen", now).apply();
            if (manual || prev == 0 || now - prev < 15 * 60 * 1000L) return;
            ZonedDateTime from = java.time.Instant.ofEpochMilli(prev).atZone(Schedule.KYIV);
            ZonedDateTime to = Schedule.now();
            // пропуск через нічну паузу (0:00–5:00) - це нормально
            boolean night = !from.toLocalDate().equals(to.toLocalDate()) || to.getHour() == QUIET_TO && to.getMinute() < 15;
            if (night) return;
            log(c, "увага", String.format(java.util.Locale.ROOT,
                    "з %02d:%02d телефон не будив застосунок (система його вимикала)", from.getHour(), from.getMinute()));
        } catch (Exception ignored) { }
    }

    private static boolean doCheck(Context c, boolean manual, String source) {
        boolean ok = true;
        String result = null; // вночі й одразу після вдалої перевірки в журнал не пишемо
        Net net = null;
        try {
            long last = prefs(c).getLong("last_ok", 0);
            boolean recent = System.currentTimeMillis() - last < 2 * 60 * 1000L;
            if (manual || (!quiet(Schedule.now()) && !recent)) {
                net = Net.acquire(c, 40_000L);
                ok = Source.refresh(c);
                if (!ok && !manual) { // мережа могла ще не прокинутись: ще одна спроба
                    Thread.sleep(15_000L);
                    ok = Source.refresh(c);
                }
                String note = prefs(c).getString("last_note", "");
                result = ok ? (note.isEmpty() ? "ок" : "ок, але " + note) : "не вдалося: " + note;
                prefs(c).edit().putBoolean("last_try_ok", ok).putLong("last_try", System.currentTimeMillis()).apply();
                Schedule s = cached(c);
                if (s != null && ok) {
                    prefs(c).edit().putLong("last_ok", System.currentTimeMillis()).apply();
                    retryTelegram(c, s);
                    checkChanges(c, s);
                    checkMorning(c, s);
                }
            }
        } catch (Throwable e) {
            ok = false;
            result = "помилка: " + e.getClass().getSimpleName() + " " + e.getMessage();
        } finally {
            if (net != null) net.release();
            if (result != null) log(c, source, result);
        }
        return ok;
    }

    /** Журнал останніх перевірок - видно в застосунку, щоб розуміти, чи працює фон. */
    static void log(Context c, String source, String result) {
        try {
            org.json.JSONArray a = new org.json.JSONArray(prefs(c).getString("log", "[]"));
            ZonedDateTime t = Schedule.now();
            String line = String.format(java.util.Locale.ROOT, "%02d.%02d %02d:%02d", t.getDayOfMonth(),
                    t.getMonthValue(), t.getHour(), t.getMinute()) + " · " + source + " · " + result;
            org.json.JSONArray b = new org.json.JSONArray().put(line);
            for (int i = 0; i < a.length() && i < 29; i++) b.put(a.getString(i));
            prefs(c).edit().putString("log", b.toString()).apply();
        } catch (Exception ignored) { }
    }

    private static void checkChanges(Context c, Schedule s) {
        ZonedDateTime t = Schedule.now();
        String q = queue(c);
        SharedPreferences p = prefs(c);
        java.util.Map<String, String> fp = new java.util.HashMap<>();
        for (java.util.Map.Entry<String, ?> en : p.getAll().entrySet()) {
            if (en.getKey().startsWith("fp_") && en.getValue() instanceof String) fp.put(en.getKey(), (String) en.getValue());
        }
        java.util.Map<String, String> before = new java.util.HashMap<>(fp);
        String head = Logic.changes(fp, s, q, t.toLocalDate());
        SharedPreferences.Editor e = p.edit();
        for (java.util.Map.Entry<String, String> en : fp.entrySet()) {
            if (!en.getValue().equals(before.get(en.getKey()))) e.putString(en.getKey(), en.getValue());
        }
        // прибрати відбитки старих днів (будь-якої черги)
        String yesterday = t.toLocalDate().minusDays(1).toString();
        for (String k : before.keySet()) {
            int us = k.lastIndexOf('_');
            if (us > 0 && k.substring(us + 1).compareTo(yesterday) < 0) e.remove(k);
        }
        e.apply();
        if (head == null || !changeOn(c)) return;
        notifyAlert(c, ID_ALERT, head + " · черга " + q, summary(s, q, t));
        sendTelegram(c, s, head);
    }

    private static void checkMorning(Context c, Schedule s) {
        ZonedDateTime t = Schedule.now();
        String today = t.toLocalDate().toString();
        if (!morningOn(c) || t.getHour() < MORNING_HOUR || t.getHour() >= MORNING_HOUR + 3) return;
        if (today.equals(prefs(c).getString("morning_done", ""))) return;
        prefs(c).edit().putString("morning_done", today).apply();
        String q = queue(c);
        notifyAlert(c, ID_MORNING, "☀️ Графік на сьогодні · черга " + q, summary(s, q, t));
        sendTelegram(c, s, null);
    }

    /** Якщо немає інтернету, повідомлення в Telegram відправиться при наступній перевірці. */
    private static void sendTelegram(Context c, Schedule s, String head) {
        if (!Telegram.on(c) || Telegram.token(c).isEmpty()) return;
        if (!Telegram.sendSchedule(c, s, head)) {
            prefs(c).edit().putString("tg_pending", head == null ? "" : head).apply();
        }
    }

    private static void retryTelegram(Context c, Schedule s) {
        String head = prefs(c).getString("tg_pending", null);
        if (head == null) return;
        if (Telegram.sendSchedule(c, s, head.isEmpty() ? null : head)) prefs(c).edit().remove("tg_pending").apply();
    }

    static String summary(Schedule s, String q, ZonedDateTime t) {
        Schedule.Day today = s.day(t.toLocalDate(), q);
        Schedule.Day tom = s.day(t.toLocalDate().plusDays(1), q);
        return Schedule.nowLine(today, t) + "\n"
                + "Сьогодні: " + Schedule.shortLine(today) + "\n"
                + "Завтра: " + Schedule.shortLine(tom);
    }

    // ---------- шторка ----------

    static Notification statusNotification(Context c) {
        ensureChannels(c);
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
        return new Notification.Builder(c, CH_STATUS)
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
    }

    /** Оновити сповіщення в шторці (без мережі). */
    static void refreshStatus(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!ongoingOn(c)) {
            c.stopService(new Intent(c, StatusService.class));
            nm.cancel(ID_STATUS);
            return;
        }
        nm.notify(ID_STATUS, statusNotification(c));
        startService(c);
        scheduleTick(c, cached(c), Schedule.now());
    }

    static void startService(Context c) {
        if (!ongoingOn(c)) return;
        try {
            c.startForegroundService(new Intent(c, StatusService.class));
        } catch (Exception ignored) { } // на нових Android з фону не можна - тоді працює просто сповіщення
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

    /**
     * Наступна перевірка через 5 хвилин, а з 0:00 - о 5:00.
     * Головний будильник ставимо як «будильник годинника» (setAlarmClock): Huawei і режим сну
     * Android його не відкладають і не вимикають, на відміну від звичайних. Через це в рядку
     * стану видно значок будильника. Запасний звичайний будильник - на 3 хвилини пізніше.
     */
    static void scheduleNextCheck(Context c) {
        ZonedDateTime t = Schedule.now();
        ZonedDateTime next = t.plusMinutes(EVERY_MIN).withSecond(0).withNano(0);
        if (quiet(next)) next = next.toLocalDate().atStartOfDay(Schedule.KYIV).plusHours(QUIET_TO);
        long at = next.toInstant().toEpochMilli();
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent main = PendingIntent.getBroadcast(c, 2,
                new Intent(c, CheckReceiver.class).putExtra("src", "будильник"),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, openApp(c)), main);
        } catch (Exception e) {
            setAlarm(c, at, main);
        }
        PendingIntent backup = PendingIntent.getBroadcast(c, 3,
                new Intent(c, CheckReceiver.class).putExtra("src", "запасний будильник"),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        setAlarm(c, at + 3 * 60 * 1000L, backup);
    }

    private static void setAlarm(Context c, long at, PendingIntent pi) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    /** Запасна перевірка кожні 15 хвилин, якщо будильник раптом не спрацює. */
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
        int next = 48;
        for (int[] sp : s.day(t.toLocalDate(), queue(c)).spansOrEmpty()) {
            if (sp[0] > cur && sp[0] < next) next = sp[0];
            if (sp[1] > cur && sp[1] < next) next = sp[1];
        }
        ZonedDateTime at = t.toLocalDate().atStartOfDay(Schedule.KYIV).plusMinutes(next * 30L).plusSeconds(5);
        PendingIntent pi = PendingIntent.getBroadcast(c, 1, new Intent(c, TickReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        setAlarm(c, at.toInstant().toEpochMilli(), pi);
    }
}
