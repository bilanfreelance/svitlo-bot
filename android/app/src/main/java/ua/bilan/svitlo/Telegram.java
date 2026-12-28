package ua.bilan.svitlo;

import android.content.Context;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.util.Locale;

/** Повідомлення в Telegram-групу через твого бота. */
final class Telegram {
    static final String DEFAULT_CHAT = "-5126512835";

    static String token(Context c) { return Updater.prefs(c).getString("tg_token", ""); }
    static String chat(Context c) { return Updater.prefs(c).getString("tg_chat", DEFAULT_CHAT); }
    static boolean on(Context c) { return Updater.prefs(c).getBoolean("tg_on", true); }

    /** head: "🔔 Графік змінився!" тощо, або null. Повертає true, якщо надіслано. */
    static boolean sendSchedule(Context c, Schedule s, String head) {
        if (!on(c) || token(c).isEmpty() || chat(c).isEmpty() || s == null) return false;
        return send(c, build(s, Updater.queue(c), Schedule.now(), head));
    }

    static String build(Schedule s, String q, ZonedDateTime t, String head) {
        Schedule.Day d0 = s.day(t.toLocalDate(), q);
        Schedule.Day d1 = s.day(t.toLocalDate().plusDays(1), q);
        StringBuilder b = new StringBuilder();
        if (head != null) b.append("<b>").append(head).append("</b>\n\n");
        b.append("⚡️ <b>Черга ").append(q).append("</b> · Волиньобленерго\n\n");
        b.append("<b>").append(Schedule.nowLine(d0, t)).append("</b>\n\n");
        b.append(block("Сьогодні", d0, Schedule.slotNow(t))).append("\n\n");
        b.append(block("Завтра", d1, -1)).append("\n\n");
        b.append("<i>Оновлено о ").append(String.format(Locale.ROOT, "%02d:%02d", t.getHour(), t.getMinute())).append("</i>");
        return b.toString();
    }

    private static String block(String label, Schedule.Day d, int cur) {
        StringBuilder b = new StringBuilder("📅 <b>").append(Schedule.title(label, d.date)).append("</b>\n");
        if (!d.available()) return b.append("⏳ Графіка ще немає").toString();
        if (d.spans.isEmpty()) return b.append("🟢 Відключень немає").toString();
        int total = 0;
        for (int[] sp : d.spans) {
            total += sp[1] - sp[0];
            String r = Schedule.hm(sp[0]) + " – " + Schedule.hm(sp[1]);
            if (cur >= 0 && sp[1] <= cur) b.append("✔️ <s>").append(r).append("</s>\n");
            else if (cur >= 0 && sp[0] <= cur) b.append("🔴 <b>").append(r).append("</b>  ← зараз\n");
            else b.append("🔴 ").append(r).append("   <i>(").append(Schedule.hours(sp[1] - sp[0])).append(")</i>\n");
        }
        return b.append("Без світла: ").append(Schedule.hours(total)).toString();
    }

    static boolean send(Context c, String html) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL("https://api.telegram.org/bot" + token(c) + "/sendMessage").openConnection();
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setConnectTimeout(15000);
            con.setReadTimeout(15000);
            con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            String body = "chat_id=" + URLEncoder.encode(chat(c), "UTF-8")
                    + "&parse_mode=HTML&disable_web_page_preview=true"
                    + "&text=" + URLEncoder.encode(html, "UTF-8");
            OutputStream os = con.getOutputStream();
            os.write(body.getBytes(StandardCharsets.UTF_8));
            os.close();
            return con.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (con != null) con.disconnect();
        }
    }
}
