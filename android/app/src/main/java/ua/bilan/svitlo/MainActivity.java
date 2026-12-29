package ua.bilan.svitlo;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.content.ComponentName;
import android.provider.Settings;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity {
    private TextView now, today, tomorrow, updated, title;
    private Button refresh;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        title = findViewById(R.id.title);
        now = findViewById(R.id.now);
        today = findViewById(R.id.today);
        tomorrow = findViewById(R.id.tomorrow);
        updated = findViewById(R.id.updated);
        refresh = findViewById(R.id.refresh);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        Spinner sp = findViewById(R.id.queue);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, Schedule.QUEUES);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        sp.setSelection(Math.max(0, Arrays.asList(Schedule.QUEUES).indexOf(Updater.queue(this))));
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                String q = Schedule.QUEUES[pos];
                if (q.equals(Updater.queue(MainActivity.this))) return;
                Updater.prefs(MainActivity.this).edit().putString("queue", q).apply();
                Updater.refreshStatus(MainActivity.this);
                render();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });

        bindSwitch(R.id.swOngoing, "ongoing");
        bindSwitch(R.id.swMorning, "morning");
        bindSwitch(R.id.swChange, "change");

        bindSwitch(R.id.swTelegram, "tg_on");
        final EditText tok = findViewById(R.id.tgToken);
        final EditText chat = findViewById(R.id.tgChat);
        final TextView res = findViewById(R.id.tgResult);
        tok.setText(Telegram.token(this));
        chat.setText(Telegram.chat(this));
        findViewById(R.id.tgTest).setOnClickListener(v -> {
            Updater.prefs(this).edit()
                    .putString("tg_token", tok.getText().toString().trim())
                    .putString("tg_chat", chat.getText().toString().trim()).apply();
            res.setText("Надсилаю…");
            new Thread(() -> {
                Schedule s = Updater.cached(getApplicationContext());
                boolean ok = s != null && Telegram.send(getApplicationContext(),
                        Telegram.build(s, Updater.queue(this), Schedule.now(), "✅ Тест із телефона"));
                runOnUiThread(() -> res.setText(ok ? "Надіслано, глянь у групу"
                        : "Не вдалося: перевір токен, chat ID і інтернет"));
            }).start();
        });

        refresh.setOnClickListener(v -> update());
        findViewById(R.id.battery).setOnClickListener(v -> startActivity(
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))));
        findViewById(R.id.batteryOpt).setOnClickListener(v -> askBatteryExemption());
        findViewById(R.id.huawei).setOnClickListener(v -> openHuaweiLaunch());

        Updater.schedulePeriodic(this);
        Updater.startService(this);
        render();
        update();
    }

    private boolean batteryFree() {
        return getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
    }

    private void askBatteryExemption() {
        if (batteryFree()) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    /** Екран Huawei «Запуск застосунків»; на інших телефонах - налаштування застосунку. */
    private void openHuaweiLaunch() {
        String[][] screens = {
                {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"},
        };
        for (String[] sc : screens) {
            try {
                startActivity(new Intent().setComponent(new ComponentName(sc[0], sc[1])));
                return;
            } catch (Exception ignored) { }
        }
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
    }

    private void renderBackground() {
        TextView st = findViewById(R.id.bgState);
        boolean free = batteryFree();
        android.content.SharedPreferences p = Updater.prefs(this);
        long bg = 0;
        for (String k : new String[]{"wake_будильник", "wake_запасний будильник", "wake_служба", "wake_запасна перевірка"})
            bg = Math.max(bg, p.getLong(k, 0));
        String last = bg == 0 ? "ще не було"
                : new SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(new Date(bg));
        st.setText((free ? "✅ Робота у фоні дозволена" : "⚠️ Android може присипляти застосунок — натисни кнопку 1")
                + "\nПеревірки: кожні 5 хв, з 5:00 до 0:00"
                + "\nОстання фонова перевірка: " + last);
        findViewById(R.id.batteryOpt).setVisibility(free ? View.GONE : View.VISIBLE);
        StringBuilder b = new StringBuilder();
        try {
            org.json.JSONArray a = new org.json.JSONArray(Updater.prefs(this).getString("log", "[]"));
            for (int i = 0; i < a.length() && i < 15; i++) b.append(a.getString(i)).append("\n");
        } catch (Exception ignored) { }
        ((TextView) findViewById(R.id.log)).setText(b.length() == 0 ? "Ще порожньо" : b.toString().trim());
    }

    private void bindSwitch(int id, final String key) {
        Switch s = findViewById(id);
        s.setChecked(Updater.prefs(this).getBoolean(key, true));
        s.setOnCheckedChangeListener((btn, on) -> {
            Updater.prefs(this).edit().putBoolean(key, on).apply();
            Updater.refreshStatus(this);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    private void update() {
        refresh.setEnabled(false);
        refresh.setText("Оновлюю…");
        new Thread(() -> {
            final boolean ok = Updater.runAll(getApplicationContext(), true);
            runOnUiThread(() -> {
                refresh.setEnabled(true);
                refresh.setText("Оновити зараз");
                render();
            });
        }).start();
    }

    private void render() {
        renderBackground();
        String q = Updater.queue(this);
        title.setText("⚡ Світло · черга " + q);
        Schedule s = Updater.cached(this);
        if (s == null) {
            now.setText("Завантажую графік…");
            today.setText("");
            tomorrow.setText("");
            updated.setText("");
            return;
        }
        ZonedDateTime t = Schedule.now();
        Schedule.Day d0 = s.day(t.toLocalDate(), q);
        Schedule.Day d1 = s.day(t.toLocalDate().plusDays(1), q);
        now.setText(Schedule.nowLine(d0, t));
        today.setText(Schedule.block("Сьогодні", d0, Schedule.slotNow(t)));
        tomorrow.setText(Schedule.block("Завтра", d1, -1));
        android.content.SharedPreferences p = Updater.prefs(this);
        SimpleDateFormat hm = new SimpleDateFormat("dd.MM HH:mm", Locale.ROOT);
        String u = "Графік з сайту Волиньобленерго, востаннє отримано " + hm.format(new Date(p.getLong("fetched", 0)));
        if (!p.getBoolean("last_try_ok", true)) {
            u += "\n⚠️ О " + hm.format(new Date(p.getLong("last_try", 0)))
                    + " сайт не відповів (" + p.getString("last_note", "") + "). Показую останній отриманий графік, "
                    + "спробую знову за 5 хв.";
        }
        updated.setText(u);
    }
}
