package ua.bilan.svitlo;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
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

        Updater.schedulePeriodic(this);
        Updater.startService(this);
        render();
        update();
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
                refresh.setText(ok ? "Оновити зараз" : "Сайт не відповів, спробувати ще");
                render();
            });
        }).start();
    }

    private void render() {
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
        long f = Updater.prefs(this).getLong("fetched", 0);
        updated.setText("Перевірено о " + new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(f))
                + " · з сайту Волиньобленерго, кожні 5 хв");
    }
}
