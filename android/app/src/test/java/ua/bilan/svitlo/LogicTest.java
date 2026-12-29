package ua.bilan.svitlo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Прогін застосунку через усі стани сторінки сайту. Кожен тест - «що показує сайт» і
 * «що має показати застосунок та чи має прийти сповіщення».
 */
public class LogicTest {
    static final String Q = "1.2";
    static final LocalDate D28 = LocalDate.of(2026, 12, 28), D29 = D28.plusDays(1), D30 = D28.plusDays(2), D31 = D28.plusDays(3);

    // ---------- уявний телефон: збережений стан + уявний сайт ----------

    /** Що «намальовано» на кожній уявній картинці: черга 1.2 -> відключення. */
    static final Map<String, int[][]> PICTURES = new HashMap<>();
    static final Set<String> BROKEN = new HashSet<>();

    static String pic(String name, int[]... spans) {
        String url = Logic.API + "/media/2026/12/" + name + "_GPV.png";
        PICTURES.put(url, spans);
        return url;
    }

    static final Logic.Images FAKE = url -> {
        if (BROKEN.contains(url)) throw new Exception("зіпсована картинка");
        int[][] sp = PICTURES.get(url);
        if (sp == null) throw new Exception("немає такої картинки");
        JSONObject q = new JSONObject();
        for (String name : Schedule.QUEUES) q.put(name, new JSONArray());
        JSONArray a = new JSONArray();
        for (int[] s : sp) a.put(new JSONArray().put(s[0]).put(s[1]));
        q.put(Q, a);
        return q;
    };

    static final class Phone {
        String json, imgmap = "{}";
        final Map<String, String> fp = new HashMap<>();
        final List<String> alerts = new ArrayList<>();
        int downloads;
        LocalDate today = D28;
        String lastNote;
        boolean lastOk;

        /** Одна перевірка: що зараз на поличках сайту. */
        Phone check(Logic.Shelf today, Logic.Shelf tomorrow) {
            Logic.Images counting = url -> { downloads++; return FAKE.queues(url); };
            Logic.Result r = Logic.refresh(json, imgmap, new Logic.Shelf[]{today, tomorrow}, counting,
                    this.today, this.today + "T12:00");
            lastOk = r.ok;
            lastNote = r.note;
            if (r.ok) {
                json = r.json;
                imgmap = r.imgmap;
                try {
                    String head = Logic.changes(fp, new Schedule(json), Q, this.today);
                    if (head != null) alerts.add(head);
                } catch (Exception e) { throw new RuntimeException(e); }
            }
            return this;
        }

        String day(LocalDate d) {
            if (json == null) return "нічого";
            try { return Schedule.shortLine(new Schedule(json).day(d, Q)); }
            catch (Exception e) { throw new RuntimeException(e); }
        }

        String lastAlert() { return alerts.isEmpty() ? null : alerts.get(alerts.size() - 1); }
    }

    static Logic.Shelf img(String url) { return Logic.Shelf.image(url); }
    static Logic.Shelf empty() { return Logic.Shelf.empty(); }
    static Logic.Shelf err500() { return Logic.Shelf.failed("сайт видав помилку 500"); }

    static int[] s(int from, int to) { return new int[]{from, to}; }

    // ---------- відповіді сайту ----------

    static String option(String key, String value) {
        return "{\"@context\":\"/api/contexts/Options\",\"hydra:member\":[{\"id\":7,\"option_key\":\"" + key
                + "\",\"value\":\"" + value.replace("/", "\\/") + "\",\"date\":\"2026-12-29T16:04:19+00:00\"}],\"hydra:totalItems\":1}";
    }

    @Test public void сайтВіддаєКартинку() {
        Logic.Shelf s = Logic.readOption(option("pw_gpv_image_today", "/media/2026/12/6b33c7f7dc9dd_GPV.png"), "pw_gpv_image_today");
        assertTrue(s.ok);
        assertEquals("https://api-voe-poweron.inneti.net/media/2026/12/6b33c7f7dc9dd_GPV.png", s.url);
    }

    @Test public void порожняПоличкаЦеНеПомилка() {
        Logic.Shelf s = Logic.readOption(option("pw_gpv_image_tomorrow", ""), "pw_gpv_image_tomorrow");
        assertTrue(s.ok);
        assertNull(s.url);
    }

    @Test public void дивніВідповідіЦеПомилкаАНеВідсутністьГрафіка() {
        String k = "pw_gpv_image_today";
        assertFalse(Logic.readOption("{}", k).ok);                       // так сайт відповідав серверам Supabase
        assertFalse(Logic.readOption("", k).ok);
        assertFalse(Logic.readOption(null, k).ok);
        assertFalse(Logic.readOption("<html><h1>Oops! An Error Occurred</h1></html>", k).ok); // помилка 500
        assertFalse(Logic.readOption("{\"hydra:member\":", k).ok);       // обірвана відповідь
        assertTrue(Logic.readOption("{\"hydra:member\":[]}", k).ok);     // порожній список - графіка немає
        assertNull(Logic.readOption("{\"hydra:member\":[]}", k).url);
        // чужий ключ у відповіді не підхоплюємо
        assertNull(Logic.readOption(option("pw_gpv_image_tomorrow", "/media/x.png"), k).url);
    }

    @Test public void справжніВідповідіСайту() throws Exception {
        File dir = new File(getClass().getClassLoader().getResource("real").toURI());
        int seen = 0;
        for (File d : dir.listFiles()) {
            for (int i = 0; i < 2; i++) {
                File f = new File(d, Logic.KEYS[i] + ".json");
                if (!f.exists()) continue;
                Logic.Shelf sh = Logic.readOption(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), Logic.KEYS[i]);
                assertTrue(f + ": " + sh, sh.ok);
                if (sh.url != null) {
                    File png = new File(d, sh.url.substring(sh.url.lastIndexOf('/') + 1));
                    assertTrue("картинка поруч: " + png, png.exists());
                    JSONObject q = parseFile(png);
                    assertEquals(12, q.length());
                    seen++;
                }
            }
        }
        assertTrue("має бути хоч одна справжня картинка", seen > 0);
    }

    // ---------- розбір справжніх картинок ----------

    /** Читає картинку звичайною Java (у збірці для Android її класів не видно, тому через reflection). */
    static JSONObject parseStream(InputStream in) throws Exception {
        Object im = Class.forName("javax.imageio.ImageIO").getMethod("read", InputStream.class).invoke(null, in);
        if (im == null) throw new Exception("це не картинка");
        Class<?> c = im.getClass();
        int w = (Integer) c.getMethod("getWidth").invoke(im), h = (Integer) c.getMethod("getHeight").invoke(im);
        int[] px = (int[]) c.getMethod("getRGB", int.class, int.class, int.class, int.class, int[].class, int.class, int.class)
                .invoke(im, 0, 0, w, h, null, 0, w);
        return Logic.parsePixels(px, w, h);
    }

    static JSONObject parseFile(File f) throws Exception {
        try (InputStream in = new java.io.FileInputStream(f)) { return parseStream(in); }
    }

    static JSONObject parseRes(String name) throws Exception {
        try (InputStream in = LogicTest.class.getClassLoader().getResourceAsStream(name)) { return parseStream(in); }
    }

    @Test public void справжняКартинка29грудня() throws Exception {
        JSONObject q = parseRes("gpv_2026-12-29_early.png");
        assertEquals("[[31,38]]", q.getJSONArray("1.2").toString()); // 15:30–19:00, як на сайті
        for (String name : Schedule.QUEUES) assertTrue(name, q.has(name));
    }

    @Test public void справжняКартинкаСайту29грудня1647() throws Exception {
        JSONObject q = parseRes("real/2026-12-29_1514/6b33c7f7dc9dd_GPV.png");
        assertEquals("[[35,38]]", q.getJSONArray("1.2").toString()); // 17:30–19:00
        assertEquals("[[35,38]]", q.getJSONArray("1.1").toString());
        assertEquals("[[38,45]]", q.getJSONArray("3.1").toString()); // 19:00–22:30
        assertEquals("[[38,45]]", q.getJSONArray("4.2").toString());
        assertEquals("[]", q.getJSONArray("5.1").toString());
        assertEquals("[]", q.getJSONArray("6.2").toString());
    }

    @Test(expected = Exception.class)
    public void неКартинкаГрафіка() throws Exception {
        int w = 300, h = 200;
        int[] px = new int[w * h];
        java.util.Arrays.fill(px, 0xffffffff);
        Logic.parsePixels(px, w, h);
    }

    // ---------- стани сторінки ----------

    @Test public void немаєЖодноїКартинки() {
        Phone p = new Phone().check(empty(), empty());
        assertTrue(p.lastOk);
        assertEquals("графіка ще немає", p.day(D28));
        assertEquals("графіка ще немає", p.day(D29));
        assertTrue(p.alerts.isEmpty());
    }

    @Test public void лишеСьогодні() {
        Phone p = new Phone().check(img(pic("a1", s(14, 23))), empty());
        assertEquals("07:00–11:30", p.day(D28));
        assertEquals("графіка ще немає", p.day(D29));
        assertTrue("перший запуск - без сповіщень", p.alerts.isEmpty());
    }

    @Test public void лишеЗавтра() {
        Phone p = new Phone().check(empty(), img(pic("b1", s(30, 37))));
        assertEquals("графіка ще немає", p.day(D28));
        assertEquals("15:00–18:30", p.day(D29));
    }

    @Test public void обидві() {
        Phone p = new Phone().check(img(pic("c1", s(14, 23))), img(pic("c2", s(30, 37))));
        assertEquals("07:00–11:30", p.day(D28));
        assertEquals("15:00–18:30", p.day(D29));
    }

    @Test public void зявивсяГрафікНаЗавтра() {
        String t = pic("d1", s(14, 23));
        Phone p = new Phone().check(img(t), empty()).check(img(t), empty());
        assertTrue(p.alerts.isEmpty());
        p.check(img(t), img(pic("d2", s(2, 6))));
        assertEquals("01:00–03:00", p.day(D29));
        assertEquals("📅 З'явився графік на завтра", p.lastAlert());
        assertEquals(1, p.alerts.size());
        p.check(img(t), img("https://api-voe-poweron.inneti.net/media/2026/12/d2_GPV.png"));
        assertEquals("повторна перевірка нічого не шле", 1, p.alerts.size());
    }

    @Test public void графікНаСьогодніОновилиНовоюКартинкою() {
        Phone p = new Phone().check(img(pic("e1", s(14, 23))), empty());
        p.check(img(pic("e2", s(14, 20))), empty());
        assertEquals("07:00–10:00", p.day(D28));
        assertEquals("🔔 Графік змінився!", p.lastAlert());
    }

    @Test public void новаКартинкаАлеГрафікТойСамий() {
        Phone p = new Phone().check(img(pic("f1", s(14, 23))), empty());
        p.check(img(pic("f2", s(14, 23))), empty());
        assertTrue("той самий графік - без сповіщення", p.alerts.isEmpty());
    }

    @Test public void завтраОновилиДоПівночі() {
        String t = pic("g0", s(14, 23));
        Phone p = new Phone().check(img(t), empty()).check(img(t), img(pic("g1", s(2, 6))));
        p.check(img(t), img(pic("g2", s(2, 8))));
        assertEquals("01:00–04:00", p.day(D29));
        assertEquals("🔔 Графік змінився!", p.lastAlert());
    }

    @Test public void переходЧерезПівнічСайтПереклавКартинку() {
        String y = pic("h0", s(14, 23)), t = pic("h1", s(30, 37));
        Phone p = new Phone().check(img(y), empty()).check(img(y), img(t));
        assertEquals(1, p.alerts.size()); // з'явився на завтра
        p.today = D29;
        // о 5:00 сайт уже переклав: вчорашнє «завтра» тепер на поличці «сьогодні», «завтра» порожнє
        p.check(img(t), empty());
        assertEquals("15:00–18:30", p.day(D29));
        assertEquals("графіка ще немає", p.day(D30));
        assertEquals("перехід через північ - без сповіщення", 1, p.alerts.size());
    }

    @Test public void переходЧерезПівнічСайтЩеНеПереклав() {
        String y = pic("i0", s(14, 23)), t = pic("i1", s(30, 37));
        Phone p = new Phone().check(img(y), empty()).check(img(y), img(t));
        p.today = D29;
        // сайт ще показує вчорашні полички
        p.check(img(y), img(t));
        assertEquals("вчорашня картинка не стає сьогоднішньою", "15:00–18:30", p.day(D29));
        assertEquals("графіка ще немає", p.day(D30));
        assertEquals(1, p.alerts.size());
        // потім переклав
        p.check(img(t), empty());
        assertEquals("15:00–18:30", p.day(D29));
        assertEquals(1, p.alerts.size());
    }

    @Test public void переходЧерезПівнічСайтПерезалившиКартинку() {
        String y = pic("j0", s(14, 23)), t = pic("j1", s(30, 37));
        Phone p = new Phone().check(img(y), empty()).check(img(y), img(t));
        p.today = D29;
        // уночі сайт поклав на «сьогодні» нову копію з тим самим графіком
        p.check(img(pic("j2", s(30, 37))), empty());
        assertEquals("15:00–18:30", p.day(D29));
        assertEquals(1, p.alerts.size());
    }

    @Test public void поличкаСьогодніТимчасовоПорожня() {
        String t = pic("k1", s(14, 23));
        Phone p = new Phone().check(img(t), empty());
        p.check(empty(), empty()); // сайт перекладає картинки
        assertEquals("відомий графік не зникає", "07:00–11:30", p.day(D28));
        p.check(img(t), empty());
        assertEquals("07:00–11:30", p.day(D28));
        assertTrue(p.alerts.isEmpty());
    }

    @Test public void поличкаЗавтраТимчасовоПорожня() {
        String t = pic("l0", s(14, 23)), m = pic("l1", s(2, 6));
        Phone p = new Phone().check(img(t), empty()).check(img(t), img(m));
        p.check(img(t), empty());
        assertEquals("01:00–03:00", p.day(D29));
        p.check(img(t), img(m));
        assertEquals("лише одне сповіщення «з'явився»", 1, p.alerts.size());
    }

    @Test public void сайтВидаєПомилкуНаСьогодні() {
        String t = pic("m0", s(14, 23));
        Phone p = new Phone().check(img(t), empty());
        p.check(err500(), img(pic("m1", s(2, 6))));
        assertTrue("завтра все одно оновилось", p.lastOk);
        assertEquals("07:00–11:30", p.day(D28));
        assertEquals("01:00–03:00", p.day(D29));
        assertTrue(p.lastNote.contains("500"));
        assertEquals("📅 З'явився графік на завтра", p.lastAlert());
    }

    @Test public void сайтВидаєПомилкуНаЗавтра() {
        String t = pic("n0", s(14, 23)), m = pic("n1", s(2, 6));
        Phone p = new Phone().check(img(t), img(m));
        p.check(img(pic("n2", s(14, 18))), err500());
        assertEquals("07:00–09:00", p.day(D28));
        assertEquals("01:00–03:00", p.day(D29));
        assertEquals("🔔 Графік змінився!", p.lastAlert());
    }

    @Test public void сайтНеВідповідаєЗовсім() {
        String t = pic("o0", s(14, 23));
        Phone p = new Phone().check(img(t), empty());
        String before = p.json;
        p.check(err500(), Logic.Shelf.failed("немає зв'язку з сайтом"));
        assertFalse(p.lastOk);
        assertEquals("збережений графік не чіпаємо", before, p.json);
        assertEquals("07:00–11:30", p.day(D28));
        assertTrue(p.alerts.isEmpty());
        p.check(img(t), empty());
        assertTrue("після відновлення - без зайвих сповіщень", p.alerts.isEmpty());
    }

    @Test public void першийЗапускПідЧасЗбою() {
        Phone p = new Phone().check(err500(), err500());
        assertFalse(p.lastOk);
        assertEquals("нічого", p.day(D28));
        p.check(img(pic("p0", s(14, 23))), empty());
        assertEquals("07:00–11:30", p.day(D28));
    }

    @Test public void картинкаНеРозпізналась() {
        String t = pic("q0", s(14, 23)), bad = pic("q1", s(14, 20));
        BROKEN.add(bad);
        Phone p = new Phone().check(img(t), empty());
        p.check(img(bad), empty());
        assertTrue(p.lastOk);
        assertEquals("лишається попередній графік", "07:00–11:30", p.day(D28));
        assertTrue(p.lastNote.contains("картинку"));
        assertTrue(p.alerts.isEmpty());
        // наступного разу картинка прочиталась
        BROKEN.remove(bad);
        p.check(img(bad), empty());
        assertEquals("07:00–10:00", p.day(D28));
        assertEquals("🔔 Графік змінився!", p.lastAlert());
    }

    @Test public void зіпсованіЗбереженіДані() {
        Phone p = new Phone();
        p.imgmap = "не json";
        p.json = "{битий";
        p.check(img(pic("r0", s(14, 23))), empty());
        assertTrue(p.lastOk);
        assertEquals("07:00–11:30", p.day(D28));
    }

    @Test public void картинкуКачаємоОдинРаз() {
        String t = pic("s0", s(14, 23));
        Phone p = new Phone();
        for (int i = 0; i < 20; i++) p.check(img(t), empty());
        assertEquals(1, p.downloads);
    }

    @Test public void старіКартинкиНеНакопичуються() throws Exception {
        Phone p = new Phone();
        for (int d = 0; d < 10; d++) {
            p.today = D28.plusDays(d);
            p.check(img(pic("u" + d, s(14, 23))), img(pic("v" + d, s(2, 6))));
        }
        assertTrue("у пам'яті не більше кількох картинок", new JSONObject(p.imgmap).length() <= 6);
        // і графік за кожен день правильний
        assertEquals("07:00–11:30", p.day(p.today));
    }

    @Test public void графікБезВідключень() {
        Phone p = new Phone().check(img(pic("w0", s(14, 23))), empty());
        p.check(img(pic("w1")), empty());
        assertEquals("без відключень", p.day(D28));
        assertEquals("🔔 Графік змінився!", p.lastAlert());
    }

    /** Три дні поспіль, як на справжньому сайті: оновлення, збої, переходи через північ. */
    @Test public void триДніПоспіль() {
        Phone p = new Phone();
        String a = pic("x28", s(14, 23));
        p.check(img(a), empty());                                  // 28.12 ранок
        p.check(err500(), empty());                                // збій
        String b = pic("x28b", s(16, 23));
        p.check(img(b), empty());                                  // оновили сьогодні
        assertEquals("🔔 Графік змінився!", p.lastAlert());
        String c = pic("x29", s(31, 38));
        p.check(img(b), img(c));                                   // 22:11 з'явилось завтра
        assertEquals("📅 З'явився графік на завтра", p.lastAlert());
        p.check(empty(), img(c));                                  // перекладають
        p.today = D29;
        p.check(img(c), empty());                                  // 29.12 5:00
        assertEquals("15:30–19:00", p.day(D29));
        String c2 = pic("x29b", s(31, 36));
        p.check(img(c2), err500());                                // оновили, «завтра» з помилкою
        assertEquals("15:30–18:00", p.day(D29));
        String d = pic("x30", s(2, 4));
        p.check(img(c2), img(d));
        p.today = D30;
        p.check(img(c2), img(d));                                  // сайт ще не переклав
        assertEquals("01:00–02:00", p.day(D30));
        assertEquals("графіка ще немає", p.day(D31));
        p.check(img(d), empty());
        p.today = D31;
        p.check(img(pic("x31", s(10, 12))), empty());
        assertEquals("05:00–06:00", p.day(D31));
        assertEquals(java.util.Arrays.asList(
                "🔔 Графік змінився!",
                "📅 З'явився графік на завтра",
                "🔔 Графік змінився!",
                "📅 З'явився графік на завтра"), p.alerts.subList(0, 4));
        assertEquals("31.12 зранку - перший погляд на цей день, без сповіщення? ні: учора «завтра» не було",
                "📅 З'явився графік на сьогодні", p.lastAlert());
    }
}
