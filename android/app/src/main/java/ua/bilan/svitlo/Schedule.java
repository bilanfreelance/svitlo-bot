package ua.bilan.svitlo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Графік з файлу schedule.json, який публікує скрипт svitlo.py. */
final class Schedule {
    static final ZoneId KYIV = ZoneId.of("Europe/Kiev");
    static final String[] QUEUES = {"1.1", "1.2", "2.1", "2.2", "3.1", "3.2",
            "4.1", "4.2", "5.1", "5.2", "6.1", "6.2"};
    private static final String[] WD = {"пн", "вт", "ср", "чт", "пт", "сб", "нд"};

    /** Відключення одного дня: пари [початок, кінець) у півгодинах; null = графіка немає. */
    static final class Day {
        final LocalDate date;
        final List<int[]> spans;
        Day(LocalDate date, List<int[]> spans) { this.date = date; this.spans = spans; }
        boolean available() { return spans != null; }
        List<int[]> spansOrEmpty() { return spans == null ? new ArrayList<int[]>() : spans; }
    }

    final String updatedAt;
    private final JSONArray days;

    Schedule(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        updatedAt = o.optString("updated_at", "");
        days = o.getJSONArray("days");
    }

    Day day(LocalDate date, String queue) {
        for (int i = 0; i < days.length(); i++) {
            JSONObject d = days.optJSONObject(i);
            if (d == null || !date.toString().equals(d.optString("date"))) continue;
            if (!d.optBoolean("available")) return new Day(date, null);
            JSONObject qs = d.optJSONObject("queues");
            JSONArray arr = qs == null ? null : qs.optJSONArray(queue);
            List<int[]> spans = new ArrayList<>();
            if (arr != null) {
                for (int j = 0; j < arr.length(); j++) {
                    JSONArray p = arr.optJSONArray(j);
                    if (p != null) spans.add(new int[]{p.optInt(0), p.optInt(1)});
                }
            }
            return new Day(date, spans);
        }
        return new Day(date, null);
    }

    // ---------- форматування ----------

    static ZonedDateTime now() { return ZonedDateTime.now(KYIV); }

    static int slotNow(ZonedDateTime t) { return t.getHour() * 2 + t.getMinute() / 30; }

    static String hm(int slot) {
        return String.format(Locale.ROOT, "%02d:%02d", slot / 2, (slot % 2) * 30);
    }

    static String hours(int slots) {
        if (slots % 2 == 0) return (slots / 2) + " год";
        return (slots / 2) + ",5 год";
    }

    static String range(int[] s) { return hm(s[0]) + "–" + hm(s[1]); }

    static String title(String label, LocalDate d) {
        return label + ", " + WD[d.getDayOfWeek().getValue() - 1] + " "
                + String.format(Locale.ROOT, "%02d.%02d", d.getDayOfMonth(), d.getMonthValue());
    }

    /** Коротко в один рядок: "07:00–11:30, 15:00–18:30". */
    static String shortLine(Day d) {
        if (!d.available()) return "графіка ще немає";
        if (d.spans.isEmpty()) return "без відключень";
        StringBuilder b = new StringBuilder();
        for (int[] s : d.spans) {
            if (b.length() > 0) b.append(", ");
            b.append(range(s));
        }
        return b.toString();
    }

    /** Для блоку на екрані. cur < 0 — не позначати минулі. */
    static String block(String label, Day d, int cur) {
        StringBuilder b = new StringBuilder(title(label, d.date)).append("\n");
        if (!d.available()) return b.append("⏳ Графіка ще немає").toString();
        if (d.spans.isEmpty()) return b.append("🟢 Відключень немає").toString();
        int total = 0;
        for (int[] s : d.spans) {
            total += s[1] - s[0];
            if (cur >= 0 && s[1] <= cur) b.append("✔️ ").append(range(s)).append("  (минуло)\n");
            else if (cur >= 0 && s[0] <= cur) b.append("🔴 ").append(range(s)).append("  ← зараз\n");
            else b.append("🔴 ").append(range(s)).append("  (").append(hours(s[1] - s[0])).append(")\n");
        }
        return b.append("Без світла: ").append(hours(total)).toString();
    }

    /** Стан зараз: "⚫ Світла немає до 11:30" або "💡 Світло є, відключення о 15:00". */
    static String nowLine(Day today, ZonedDateTime t) {
        if (!today.available()) return "⏳ Графіка на сьогодні ще немає";
        int cur = slotNow(t);
        for (int[] s : today.spans) {
            if (s[0] <= cur && cur < s[1]) return "⚫ Світла немає до " + hm(s[1]);
        }
        for (int[] s : today.spans) {
            if (s[0] > cur) return "💡 Світло є, відключення о " + hm(s[0]);
        }
        return "💡 Світло є, сьогодні відключень більше немає";
    }

    /** Відбиток для виявлення змін: "14-23,30-37", "" (без відключень) або null. */
    static String fingerprint(Day d) {
        if (!d.available()) return null;
        StringBuilder b = new StringBuilder();
        for (int[] s : d.spans) {
            if (b.length() > 0) b.append(',');
            b.append(s[0]).append('-').append(s[1]);
        }
        return b.toString();
    }
}
