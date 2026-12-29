package ua.bilan.svitlo;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

/** Читає графік прямо з сайту Волиньобленерго. Що робити з відповідями, вирішує Logic. */
final class Source {

    /** Оновлює збережений графік. true - хоч одна поличка сайту відповіла. */
    static boolean refresh(Context c) {
        SharedPreferences p = Updater.prefs(c);
        LocalDate today = Schedule.now().toLocalDate();
        final Logic.Shelf[] shelves = new Logic.Shelf[2];
        // обидві полички питаємо одночасно, щоб перевірка була коротшою
        Thread[] th = new Thread[2];
        for (int i = 0; i < 2; i++) {
            final int k = i;
            th[i] = new Thread(() -> shelves[k] = fetchShelf(Logic.KEYS[k]));
            th[i].start();
        }
        for (int i = 0; i < 2; i++) {
            try { th[i].join(45000); } catch (InterruptedException ignored) { }
            if (shelves[i] == null) shelves[i] = Logic.Shelf.failed("сайт довго не відповідав");
        }

        Logic.Result r = Logic.refresh(p.getString("json", null), p.getString("imgmap", "{}"), shelves,
                url -> parse(download(url)), today, Schedule.now().toString());
        SharedPreferences.Editor e = p.edit().putString("last_note", r.note);
        if (r.ok) {
            e.putString("json", r.json).putString("imgmap", r.imgmap).putLong("fetched", System.currentTimeMillis());
        }
        e.apply();
        return r.ok;
    }

    /** Одна поличка. Якщо сайт видав помилку сервера, пробуємо ще раз через кілька секунд. */
    private static Logic.Shelf fetchShelf(String key) {
        Logic.Shelf s = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (attempt > 0) {
                try { Thread.sleep(attempt * 4000L); } catch (InterruptedException ignored) { }
            }
            try {
                s = Logic.readOption(new String(download(Logic.API + "/api/options?option_key=" + key),
                        StandardCharsets.UTF_8), key);
                if (s.ok) return s;
            } catch (HttpError he) {
                s = Logic.Shelf.failed("сайт видав помилку " + he.code);
                if (he.code < 500 && he.code != 429) return s; // повтор не допоможе
            } catch (IOException io) {
                return Logic.Shelf.failed("немає зв'язку з сайтом (" + io.getClass().getSimpleName() + ")");
            } catch (Exception ex) {
                s = Logic.Shelf.failed(String.valueOf(ex.getMessage()));
            }
        }
        return s;
    }

    static final class HttpError extends Exception {
        final int code;
        HttpError(int code) { super("HTTP " + code); this.code = code; }
    }

    private static byte[] download(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        try {
            con.setConnectTimeout(10000);
            con.setReadTimeout(15000);
            con.setUseCaches(false);
            con.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
            con.setRequestProperty("Accept", "application/ld+json, application/json, image/png, */*");
            con.setRequestProperty("Accept-Language", "uk-UA,uk;q=0.9");
            con.setRequestProperty("Referer", "https://voe-poweron.inneti.net/");
            con.setRequestProperty("Origin", "https://voe-poweron.inneti.net");
            int code = con.getResponseCode();
            if (code != 200) throw new HttpError(code);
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

    static JSONObject parse(byte[] png) throws Exception {
        Bitmap bm = BitmapFactory.decodeByteArray(png, 0, png.length);
        if (bm == null) throw new Exception("не вдалося відкрити картинку");
        int w = bm.getWidth(), h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        bm.recycle();
        return Logic.parsePixels(px, w, h);
    }
}
