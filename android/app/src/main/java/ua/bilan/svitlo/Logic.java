package ua.bilan.svitlo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Уся логіка графіка без Android: як читати відповіді сайту, як складати дні і коли сповіщати.
 * Її перевіряють тести (src/test), і збірка не пройде, якщо тест упаде.
 *
 * Головні правила:
 * 1. Сайт має дві «полички» - сьогодні й завтра - і сам перекладає картинки між ними.
 *    Кожна картинка запам'ятовує дату, з якою її вперше побачили: поличка «сьогодні» - сьогодні,
 *    «завтра» - завтра. Переїзд на іншу поличку дату не змінює.
 * 2. Якщо для дня колись був графік, він не зникає, поки не з'явиться новіша картинка на цей день.
 *    Порожня поличка, помилка сайту чи нерозпізнана картинка нічого не стирають.
 * 3. Помилка однієї полички не заважає оновити іншу.
 */
final class Logic {
    static final String API = "https://api-voe-poweron.inneti.net";
    static final String[] KEYS = {"pw_gpv_image_today", "pw_gpv_image_tomorrow"};
    static final String[] SHELF_NAMES = {"сьогодні", "завтра"};

    private Logic() { }

    // ---------- відповідь однієї полички ----------

    static final class Shelf {
        final boolean ok;      // сайт відповів зрозуміло
        final String url;      // повна адреса картинки або null, якщо поличка порожня
        final String error;    // чому не вдалося (коли ok == false)

        private Shelf(boolean ok, String url, String error) { this.ok = ok; this.url = url; this.error = error; }
        static Shelf image(String url) { return new Shelf(true, url, null); }
        static Shelf empty() { return new Shelf(true, null, null); }
        static Shelf failed(String why) { return new Shelf(false, null, why); }
        @Override public String toString() { return ok ? (url == null ? "порожньо" : url) : "помилка: " + error; }
    }

    /** Розбирає відповідь сайту для однієї полички. Усе незвичне - помилка, а не «графіка немає». */
    static Shelf readOption(String body, String key) {
        if (body == null) return Shelf.failed("порожня відповідь");
        String b = body.trim();
        if (!b.startsWith("{")) return Shelf.failed("сайт віддав сторінку замість даних");
        try {
            JSONObject j = new JSONObject(b);
            JSONArray m = j.optJSONArray("hydra:member");
            if (m == null) return Shelf.failed("сайт віддав відповідь без графіка");
            for (int i = 0; i < m.length(); i++) {
                JSONObject o = m.optJSONObject(i);
                if (o == null) continue;
                String k = o.optString("option_key", o.optString("optionKey", key));
                if (!key.equals(k)) continue;
                String v = o.optString("value", "").trim();
                if (v.isEmpty()) return Shelf.empty();
                return Shelf.image(v.startsWith("http") ? v : API + (v.startsWith("/") ? "" : "/") + v);
            }
            return Shelf.empty();
        } catch (Exception e) {
            return Shelf.failed("сайт віддав зіпсовану відповідь");
        }
    }

    // ---------- оновлення збереженого графіка ----------

    interface Images {
        /** Завантажити й розпізнати картинку: черга -> [[початок, кінець), ...] у півгодинах. */
        JSONObject queues(String url) throws Exception;
    }

    static final class Result {
        boolean ok;          // хоч одна поличка відповіла
        String json;         // збережений графік (як був, якщо ok == false)
        String imgmap;       // картинка -> її дата і розпізнані черги
        String note = "";    // що пішло не так (порожньо - все добре)
    }

    static Result refresh(String oldJson, String imgmapJson, Shelf[] shelves, Images images,
                          LocalDate today, String nowIso) {
        Result r = new Result();
        r.json = oldJson;
        r.imgmap = imgmapJson;
        List<String> notes = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            if (!shelves[i].ok) notes.add(SHELF_NAMES[i] + ": " + shelves[i].error);
        }
        if (!shelves[0].ok && !shelves[1].ok) {
            r.ok = false;
            r.note = shelves[0].error.equals(shelves[1].error) ? shelves[0].error : String.join("; ", notes);
            return r;
        }

        String[] dates = {today.toString(), today.plusDays(1).toString()};
        JSONObject map;
        try { map = new JSONObject(imgmapJson == null ? "{}" : imgmapJson); }
        catch (Exception e) { map = new JSONObject(); }

        try {
            // нові картинки: завантажити один раз і запам'ятати їхню дату
            for (int i = 0; i < 2; i++) {
                String url = shelves[i].url;
                if (url == null || map.has(url)) continue;
                try {
                    JSONObject q = images.queues(url);
                    map.put(url, new JSONObject().put("date", dates[i]).put("queues", q));
                } catch (Exception e) {
                    notes.add("не вдалося прочитати картинку на " + SHELF_NAMES[i] + " (" + e.getMessage() + ")");
                }
            }

            JSONArray days = new JSONArray();
            for (int d = 0; d < 2; d++) {
                JSONObject found = null;
                for (int k : new int[]{d, 1 - d}) { // спершу «своя» поличка
                    String url = shelves[k].url;
                    JSONObject e = url == null ? null : map.optJSONObject(url);
                    if (e != null && dates[d].equals(e.optString("date"))) { found = e; break; }
                }
                JSONObject day;
                if (found != null) {
                    day = new JSONObject().put("date", dates[d]).put("available", true)
                            .put("queues", found.getJSONObject("queues"));
                } else {
                    day = previousDay(oldJson, dates[d]); // правило 2: відомий графік не стираємо
                    if (day == null) day = new JSONObject().put("date", dates[d]).put("available", false);
                }
                days.put(day);
            }

            // прибрати картинки старші за вчора
            String yesterday = today.minusDays(1).toString();
            JSONObject pruned = new JSONObject();
            Iterator<String> it = map.keys();
            while (it.hasNext()) {
                String u = it.next();
                JSONObject e = map.optJSONObject(u);
                if (e != null && e.optString("date").compareTo(yesterday) >= 0) pruned.put(u, e);
            }

            String updatedAt = null;
            if (oldJson != null) {
                try {
                    JSONObject o = new JSONObject(oldJson);
                    if (o.getJSONArray("days").toString().equals(days.toString())) updatedAt = o.optString("updated_at", null);
                } catch (Exception ignored) { }
            }
            if (updatedAt == null) updatedAt = nowIso;
            r.json = new JSONObject().put("version", 2).put("updated_at", updatedAt).put("days", days).toString();
            r.imgmap = pruned.toString();
            r.ok = true;
            r.note = String.join("; ", notes);
        } catch (Exception e) {
            r.ok = false;
            r.json = oldJson;
            r.imgmap = imgmapJson;
            r.note = "помилка в застосунку: " + e;
        }
        return r;
    }

    static JSONObject previousDay(String oldJson, String date) {
        if (oldJson == null) return null;
        try {
            JSONArray d = new JSONObject(oldJson).getJSONArray("days");
            for (int i = 0; i < d.length(); i++) {
                JSONObject o = d.getJSONObject(i);
                if (date.equals(o.optString("date")) && o.optBoolean("available")) return o;
            }
        } catch (Exception ignored) { }
        return null;
    }

    // ---------- коли сповіщати ----------

    /**
     * Порівнює графік черги з тим, що вже бачили (fp: ключ "fp_<черга>_<дата>" -> відбиток,
     * "NA" - графіка не було). Оновлює fp і повертає заголовок сповіщення або null.
     */
    static String changes(Map<String, String> fp, Schedule s, String queue, LocalDate today) {
        LocalDate[] dates = {today, today.plusDays(1)};
        boolean changed = false;
        boolean[] appeared = new boolean[2];
        for (int i = 0; i < 2; i++) {
            String key = fpKey(queue, dates[i]);
            String nw = Schedule.fingerprint(s.day(dates[i], queue));
            String old = fp.get(key); // null - цей день ще не бачили
            if (old != null && nw != null && !nw.equals(old)) {
                if ("NA".equals(old)) appeared[i] = true; else changed = true;
            }
            if (nw != null) fp.put(key, nw);
            else if (old == null) fp.put(key, "NA");
        }
        if (changed) return "🔔 Графік змінився!";
        if (appeared[0] && appeared[1]) return "📅 З'явився графік на сьогодні й завтра";
        if (appeared[0]) return "📅 З'явився графік на сьогодні";
        if (appeared[1]) return "📅 З'явився графік на завтра";
        return null;
    }

    static String fpKey(String queue, LocalDate d) { return "fp_" + queue + "_" + d; }

    // ---------- розбір картинки ----------

    private static boolean dark(int c) {
        int r = (c >> 16) & 0xff, b = c & 0xff;
        return b > 110 && r < 130 && b - r > 40;
    }

    private static boolean light(int c) {
        int r = (c >> 16) & 0xff, b = c & 0xff;
        return r > 160 && r < 200 && b > 195 && b - r > 15 && b - r < 50;
    }

    private static boolean cell(int c) { return dark(c) || light(c); }

    private static List<int[]> runs(boolean[] f, int minLen) {
        List<int[]> out = new ArrayList<>();
        int start = -1;
        for (int i = 0; i <= f.length; i++) {
            boolean v = i < f.length && f[i];
            if (v && start < 0) start = i;
            else if (!v && start >= 0) {
                if (i - start >= minLen) out.add(new int[]{start, i - 1});
                start = -1;
            }
        }
        return out;
    }

    /** Розпізнає таблиці графіка за пікселями (ARGB). */
    static JSONObject parsePixels(int[] px, int w, int h) throws Exception {
        List<int[]> cols = null;
        for (int y = h / 8; y < h * 3 / 4; y += 2) {
            boolean[] f = new boolean[w];
            for (int x = 0; x < w; x++) f[x] = cell(px[y * w + x]);
            List<int[]> segs = runs(f, Math.max(6, w / 200));
            if (segs.size() == 26) { cols = segs; break; }
        }
        if (cols == null) throw new Exception("не знайшов колонки часу");
        List<int[]> time = cols.subList(2, 26);
        // рядки шукаємо по краю колонки «Підчерга»: там клітинки завжди світлі
        int[] sub = cols.get(1);
        int lx = sub[0] + Math.max(2, (sub[1] - sub[0]) / 6);
        boolean[] fy = new boolean[h];
        for (int y = 0; y < h; y++) fy[y] = cell(px[y * w + lx]);
        List<int[]> rows = runs(fy, 4);
        if (rows.isEmpty()) throw new Exception("не знайшов рядки");
        int[] lens = new int[rows.size()];
        for (int i = 0; i < lens.length; i++) lens[i] = rows.get(i)[1] - rows.get(i)[0];
        Arrays.sort(lens);
        int med = lens[lens.length / 2];

        List<List<int[]>> chains = new ArrayList<>();
        List<int[]> cur = new ArrayList<>();
        for (int[] r : rows) {
            int len = r[1] - r[0];
            boolean ok = len >= 0.6 * med && len <= 1.6 * med;
            if (ok && !cur.isEmpty() && r[0] - cur.get(cur.size() - 1)[1] <= Math.max(4, med / 3)) cur.add(r);
            else {
                if (cur.size() >= 12) chains.add(cur);
                cur = new ArrayList<>();
                if (ok) cur.add(r);
            }
        }
        if (cur.size() >= 12) chains.add(cur);
        if (chains.size() != 2) throw new Exception("очікував 2 таблиці, знайшов " + chains.size());

        JSONObject queues = new JSONObject();
        for (int qi = 0; qi < Schedule.QUEUES.length; qi++) {
            boolean[] slots = new boolean[48];
            int k = 0;
            for (List<int[]> ch : chains) {
                int[] row = ch.get(ch.size() - 12 + qi);
                int cy = (row[0] + row[1]) / 2;
                for (int[] col : time) slots[k++] = dark(px[cy * w + (col[0] + col[1]) / 2]);
            }
            JSONArray spans = new JSONArray();
            int s = -1;
            for (int i = 0; i <= 48; i++) {
                boolean off = i < 48 && slots[i];
                if (off && s < 0) s = i;
                else if (!off && s >= 0) { spans.put(new JSONArray().put(s).put(i)); s = -1; }
            }
            queues.put(Schedule.QUEUES[qi], spans);
        }
        return queues;
    }
}
