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

    /** Оновлює збережений графік. true - вдалося зв'язатися з сайтом. */
    static boolean refresh(Context c) {
        SharedPreferences p = Updater.prefs(c);
        LocalDate today = Schedule.now().toLocalDate();
        LocalDate[] dates = {today, today.plusDays(1)};
        try {
            String old = p.getString("json", null);
            JSONArray days = new JSONArray();
            for (int i = 0; i < 2; i++) {
                String imgUrl = imageUrl(KEYS[i]); // немає зв'язку - виняток, старий графік лишається
                JSONObject day = new JSONObject().put("date", dates[i].toString());
                if (imgUrl == null) {
                    day.put("available", false);
                } else {
                    // Картинку качаємо лише тоді, коли вона нова: так менше інтернету й батареї.
                    String cacheKey = "img_" + i;
                    String cachedUrl = p.getString(cacheKey + "_url", null);
                    String cachedQueues = p.getString(cacheKey + "_queues", null);
                    JSONObject queues = null;
                    if (imgUrl.equals(cachedUrl) && cachedQueues != null) {
                        queues = new JSONObject(cachedQueues);
                    } else {
                        try {
                            queues = parse(download(imgUrl));
                            p.edit().putString(cacheKey + "_url", imgUrl)
                                    .putString(cacheKey + "_queues", queues.toString()).apply();
                        } catch (Exception e) {
                            // Одну картинку не вдалося прочитати: лишаємо, що було на цей день, інші дні не чіпаємо.
                            JSONObject prev = previousDay(old, dates[i].toString());
                            if (prev != null) { days.put(prev); continue; }
                        }
                    }
                    if (queues != null) day.put("available", true).put("queues", queues);
                    else day.put("available", false);
                }
                days.put(day);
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
            p.edit().putString("json", out.toString()).putLong("fetched", System.currentTimeMillis()).apply();
            return true;
        } catch (Exception e) {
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
        JSONObject j = new JSONObject(new String(download(API + "/api/options?option_key=" + key), StandardCharsets.UTF_8));
        if (!j.has("hydra:member")) throw new Exception("сайт віддав незвичну відповідь");
        JSONArray m = j.getJSONArray("hydra:member");
        if (m.length() == 0) return null;
        String v = m.getJSONObject(0).optString("value", "");
        if (v.isEmpty()) return null;
        return v.startsWith("http") ? v : API + v;
    }

    private static byte[] download(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        try {
            con.setConnectTimeout(15000);
            con.setReadTimeout(20000);
            con.setRequestProperty("Accept", "application/ld+json, application/json, image/png, */*");
            con.setRequestProperty("Referer", "https://voe-poweron.inneti.net/");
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
