package ua.bilan.svitlo;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Читає графік прямо з сайту Волиньобленерго (як браузер на телефоні) і розпізнає картинку. */
final class Source {
    private static final String API = "https://api-voe-poweron.inneti.net";
    private static final String[] KEYS = {"pw_gpv_image_today", "pw_gpv_image_tomorrow"};

    /**
     * Оновлює збережений графік. true - вдалося зв'язатися з сайтом.
     *
     * Сайт має дві «полички» - сьогодні й завтра - і перекладає картинки між ними, коли захоче
     * (наприклад, о півночі вчорашня може ще висіти на поличці «сьогодні»). Тому кожна картинка
     * запам'ятовує дату, за якою її вперше побачили: з полички «сьогодні» - сьогоднішня дата,
     * з полички «завтра» - завтрашня. Коли картинка переїжджає на іншу поличку, дата лишається її.
     */
    static boolean refresh(Context c) {
        SharedPreferences p = Updater.prefs(c);
        LocalDate today = Schedule.now().toLocalDate();
        String[] dates = {today.toString(), today.plusDays(1).toString()};
        try {
            String old = p.getString("json", null);
            JSONObject map = new JSONObject(p.getString("imgmap", "{}")); // url -> {date, queues}
            String[] urls = new String[2];
            // «Сьогодні» має відповісти обов'язково (інакше вважаємо, що сайт недоступний).
            // «Завтра» часто порожнє або сайт віддає помилку - тоді просто вважаємо, що графіка ще немає.
            urls[0] = imageUrl(KEYS[0]);
            try { urls[1] = imageUrl(KEYS[1]); } catch (Exception e) { urls[1] = null; }

            boolean failed = false;
            for (int i = 0; i < 2; i++) {
                if (urls[i] == null || map.has(urls[i])) continue;
                // Нова картинка: качаємо один раз і запам'ятовуємо її дату.
                try {
                    JSONObject queues = parse(download(urls[i]));
                    map.put(urls[i], new JSONObject().put("date", dates[i]).put("queues", queues));
                } catch (Exception e) {
                    failed = true; // спробуємо знову при наступній перевірці
                }
            }

            JSONArray days = new JSONArray();
            for (int d = 0; d < 2; d++) {
                JSONObject found = null;
                // спершу картинка зі «своєї» полички, потім з іншої
                for (int k : new int[]{d, 1 - d}) {
                    JSONObject e = urls[k] == null ? null : map.optJSONObject(urls[k]);
                    if (e != null && dates[d].equals(e.optString("date"))) { found = e; break; }
                }
                JSONObject day = new JSONObject().put("date", dates[d]);
                if (found != null) {
                    day.put("available", true).put("queues", found.getJSONObject("queues"));
                } else if (failed && previousDay(old, dates[d]) != null) {
                    day = previousDay(old, dates[d]); // нову картинку не прочитали - лишаємо, що було
                } else {
                    day.put("available", false);
                }
                days.put(day);
            }

            // Прибрати картинки старші за вчора, щоб нічого не накопичувалось.
            String yesterday = today.minusDays(1).toString();
            JSONObject pruned = new JSONObject();
            java.util.Iterator<String> it = map.keys();
            while (it.hasNext()) {
                String u = it.next();
                JSONObject e = map.getJSONObject(u);
                if (e.optString("date").compareTo(yesterday) >= 0) pruned.put(u, e);
            }

            String updatedAt = null;
            if (old != null) {
                try {
                    JSONObject o = new JSONObject(old);
                    if (o.getJSONArray("days").toString().equals(days.toString())) updatedAt = o.optString("updated_at");
                } catch (Exception ignored) { }
            }
            if (updatedAt == null) updatedAt = Schedule.now().toString();
            JSONObject out = new JSONObject().put("version", 1).put("updated_at", updatedAt).put("days", days);
            p.edit().putString("json", out.toString()).putString("imgmap", pruned.toString())
                    .putLong("fetched", System.currentTimeMillis()).apply();
            return true;
        } catch (Exception e) {
            p.edit().putString("last_error", e.getClass().getSimpleName() + ": " + e.getMessage()).apply();
            return false; // старий графік лишається як був
        }
    }

    private static JSONObject previousDay(String oldJson, String date) {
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

    private static String imageUrl(String key) throws Exception {
        String body = new String(download(API + "/api/options?option_key=" + key), StandardCharsets.UTF_8).trim();
        if (!body.startsWith("{")) throw new Exception("сайт віддав не JSON");
        JSONObject j = new JSONObject(body);
        JSONArray m = j.optJSONArray("hydra:member");
        if (m == null || m.length() == 0) return null; // картинки немає
        for (int i = 0; i < m.length(); i++) {
            JSONObject o = m.optJSONObject(i);
            if (o == null) continue;
            String k = o.optString("option_key", key);
            String v = o.optString("value", "");
            if (k.equals(key) && !v.isEmpty()) return v.startsWith("http") ? v : API + v;
        }
        return null;
    }

    private static byte[] download(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        try {
            con.setConnectTimeout(15000);
            con.setReadTimeout(20000);
            // Як звичайний браузер на телефоні: деякі сайти не відповідають «ботам» зі стандартним підписом Android.
            con.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
            con.setRequestProperty("Accept", "application/ld+json, application/json, image/png, */*");
            con.setRequestProperty("Accept-Language", "uk-UA,uk;q=0.9");
            con.setRequestProperty("Referer", "https://voe-poweron.inneti.net/");
            con.setRequestProperty("Origin", "https://voe-poweron.inneti.net");
            if (con.getResponseCode() != 200) throw new Exception("HTTP " + con.getResponseCode());
            InputStream in = con.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            con.disconnect();
        }
    }

    // ---------- розбір картинки (так само, як у svitlo.py) ----------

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

    static JSONObject parse(byte[] png) throws Exception {
        Bitmap bm = BitmapFactory.decodeByteArray(png, 0, png.length);
        if (bm == null) throw new Exception("не вдалося відкрити картинку");
        int w = bm.getWidth(), h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        bm.recycle();

        List<int[]> cols = null;
        for (int y = h / 8; y < h * 3 / 4; y += 2) {
            boolean[] f = new boolean[w];
            for (int x = 0; x < w; x++) f[x] = cell(px[y * w + x]);
            List<int[]> segs = runs(f, Math.max(6, w / 200));
            if (segs.size() == 26) { cols = segs; break; }
        }
        if (cols == null) throw new Exception("не знайшов колонки часу");
        List<int[]> time = cols.subList(2, 26);
        // рядки шукаємо по краю колонки «Підчерга»: там клітинки завжди світлі,
        // тож сусідні темні рядки не зливаються в один
        int[] sub = cols.get(1);
        int lx = sub[0] + Math.max(2, (sub[1] - sub[0]) / 6);
        boolean[] fy = new boolean[h];
        for (int y = 0; y < h; y++) fy[y] = cell(px[y * w + lx]);
        List<int[]> rows = runs(fy, 4);
        if (rows.isEmpty()) throw new Exception("не знайшов рядки");
        int[] lens = new int[rows.size()];
        for (int i = 0; i < lens.length; i++) lens[i] = rows.get(i)[1] - rows.get(i)[0];
        java.util.Arrays.sort(lens);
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
