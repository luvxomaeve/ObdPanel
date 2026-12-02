package ru.obdpanel;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Главный экран: три стрелочных прибора, плитки датчиков, подключение и ошибки. */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")
public class MainActivity extends Activity implements ObdSession.Listener {
    private static final int REQ_BT = 1;
    private static final int BG = 0xFF07090B;
    private static final int TILE_BG = 0xFF151B21;
    private static final int ACCENT = 0xFF29B6F6;
    private static final int MUTED = 0xFF90A4AE;

    /** Журнал обмена с адаптером за текущий запуск приложения. */
    static final TraceLog LOG = new TraceLog();

    /** Описание плитки: id показания, подпись, единицы, знаков после запятой. */
    private static final Object[][] TILES = {
            {Ids.COOLANT, "Охлаждающая жидкость", "°C", 0},
            {Ids.VOLTAGE, "Бортовая сеть", "В", 1},
            {Ids.FUEL_NOW, "Расход сейчас", "л/100 км", 1},
            {Ids.FUEL_AVG, "Средний расход", "л/100 км", 1},
            {Ids.ATF, "Масло АКПП", "°C", 0},
            {Ids.GEAR, "Передача", "", 0},
            {Ids.AFR, "Смесь (AFR)", "", 1},
            {Ids.INTAKE, "Воздух на впуске", "°C", 0},
            {Ids.KNOCK, "Детонация, откат угла", "°", 1},
            {Ids.THROTTLE, "Дроссель", "%", 0},
            {Ids.INJ_DUTY, "Загрузка форсунок", "%", 0},
            {Ids.TIMING, "Угол зажигания", "°", 1},
            {Ids.FUEL_LEVEL, "Топливо в баке", "%", 0},
            {Ids.OIL_TEMP, "Масло двигателя", "°C", 0},
            {Ids.LOAD, "Нагрузка двигателя", "%", 0},
            {Ids.MAF, "Расход воздуха", "г/с", 1},
            {Ids.MAP, "Давление во впуске", "кПа", 0},
            {Ids.FUEL_TRIM_SHORT, "Коррекция кратк.", "%", 1},
            {Ids.FUEL_TRIM_LONG, "Коррекция долг.", "%", 1},
    };

    private static class Tile {
        LinearLayout box;
        TextView value, unit;
        int decimals;
    }

    private SharedPreferences prefs;
    private TextView status;
    private NeedleGauge rpm, speed, aux;
    private int auxId = Ids.COOLANT;
    private LinearLayout tilesBox;
    private final Map<Integer, Tile> tiles = new HashMap<>();
    private ObdSession session;
    private boolean askedOnce;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("obd", MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        int pad = dp(8);
        root.setPadding(pad, pad, pad, pad);

        // Верхняя строка: статус и кнопки
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        status = new TextView(this);
        status.setTextColor(MUTED);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        status.setMaxLines(2);
        status.setText("Адаптер не выбран");
        top.addView(status, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button dtc = new Button(this);
        dtc.setText("Ошибки");
        dtc.setOnClickListener(v -> onDtcClick());
        top.addView(dtc);
        Button conn = new Button(this);
        conn.setText("Подключение");
        conn.setOnClickListener(v -> showConnectionDialog());
        top.addView(conn);
        Button more = new Button(this);
        more.setText("Ещё");
        more.setOnClickListener(v -> {
            PopupMenu m = new PopupMenu(this, v);
            m.getMenu().add(0, 1, 0, "Сохранить журнал обмена");
            m.getMenu().add(0, 2, 1, "О программе");
            m.setOnMenuItemClickListener(item -> {
                if (item.getItemId() == 1) saveLog();
                else showAbout();
                return true;
            });
            m.show();
        });
        top.addView(more);
        root.addView(top, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Основная часть: сверху три стрелочных прибора, снизу плитки
        LinearLayout gauges = new LinearLayout(this);
        gauges.setOrientation(LinearLayout.HORIZONTAL);
        rpm = new NeedleGauge(this);
        rpm.configure("ОБОРОТЫ ×1000", "об/мин", 0, 8000, 1000, 5, 1000, 0, 0, 6500, ACCENT);
        speed = new NeedleGauge(this);
        speed.configure("СКОРОСТЬ", "км/ч", 0, 220, 20, 4, 1, 0, 0, Float.MAX_VALUE, 0xFF66BB6A);
        aux = new NeedleGauge(this);
        setAux(Ids.COOLANT);
        gauges.addView(rpm, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        gauges.addView(speed, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        gauges.addView(aux, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        root.addView(gauges, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.7f));

        tilesBox = new LinearLayout(this);
        tilesBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(tilesBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        buildTiles(null);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Третий прибор: наддув, если машина его отдаёт, иначе температура двигателя. */
    private void setAux(int id) {
        auxId = id;
        if (id == Ids.BOOST) {
            aux.configure("НАДДУВ", "бар", -1f, 1.5f, 0.5f, 5, 1, 1, 2, 1.3f, 0xFFFFB300);
        } else {
            aux.configure("ТЕМПЕРАТУРА ОЖ", "°C", 40, 130, 10, 2, 1, 0, 0, 110, 0xFF26C6DA);
        }
    }

    /** Строит сетку плиток; если link задан — только для тех датчиков, что есть в машине. */
    private void buildTiles(CarLink link) {
        tilesBox.removeAllViews();
        tiles.clear();
        List<Object[]> shown = new ArrayList<>();
        for (Object[] t : TILES) {
            int id = (Integer) t[0];
            if (id == auxId) continue;
            boolean ok = link == null ? shown.size() < 6 : link.has(id);
            if (ok && shown.size() < 12) shown.add(t);
        }
        int cols = shown.size() <= 4 ? Math.max(1, shown.size()) : shown.size() <= 6 ? shown.size() : (shown.size() + 1) / 2;
        LinearLayout row = null;
        for (int i = 0; i < shown.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                tilesBox.addView(row, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            }
            Object[] t = shown.get(i);
            Tile tile = makeTile((String) t[1], (String) t[2], (Integer) t[3]);
            tiles.put((Integer) t[0], tile);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            int m = dp(4);
            lp.setMargins(m, m, m, m);
            row.addView(tile.box, lp);
        }
        // добиваем последний ряд пустыми ячейками, чтобы плитки были одной ширины
        if (row != null) {
            for (int i = shown.size(); i % cols != 0; i++) {
                row.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1f));
            }
        }
    }

    private Tile makeTile(String title, String unit, int decimals) {
        Tile t = new Tile();
        t.decimals = decimals;
        t.box = new LinearLayout(this);
        t.box.setOrientation(LinearLayout.VERTICAL);
        t.box.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(TILE_BG);
        bg.setCornerRadius(dp(10));
        t.box.setBackground(bg);
        t.box.setPadding(dp(6), dp(4), dp(6), dp(4));

        TextView name = new TextView(this);
        name.setText(title);
        name.setTextColor(MUTED);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(1);
        t.box.addView(name);

        t.value = new TextView(this);
        t.value.setText("—");
        t.value.setTextColor(0xFFFFFFFF);
        t.value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        t.value.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.value.setGravity(Gravity.CENTER);
        t.value.setMaxLines(1);
        t.box.addView(t.value);

        t.unit = new TextView(this);
        t.unit.setText(unit);
        t.unit.setTextColor(MUTED);
        t.unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.unit.setGravity(Gravity.CENTER);
        t.box.addView(t.unit);
        return t;
    }

    // ---------- жизненный цикл и сессия ----------

    @Override
    protected void onStart() {
        super.onStart();
        String mode = prefs.getString("mode", "");
        if (mode.isEmpty() && UsbCdcPort.find(this) != null) {
            mode = "usb";
            prefs.edit().putString("mode", mode).apply();
        }
        if (mode.isEmpty()) {
            if (!askedOnce) {
                askedOnce = true;
                showConnectionDialog();
            }
        } else {
            startSession();
        }
    }

    /** Адаптер OpenPort воткнули в USB: Android открыл приложение и уже дал доступ к устройству. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
            String mode = prefs.getString("mode", "");
            if (mode.isEmpty() || mode.equals("usb")) {
                prefs.edit().putString("mode", "usb").apply();
                startSession();
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopSession();
    }

    private void stopSession() {
        if (session != null) {
            session.shutdown();
            session = null;
        }
    }

    private void startSession() {
        stopSession();
        String mode = prefs.getString("mode", "");
        if (mode.isEmpty()) return;
        if (mode.equals("bt") && Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            status.setText("Нужно разрешение на Bluetooth — нажмите «Подключение»");
            return;
        }
        rpm.clear();
        speed.clear();
        aux.clear();
        LOG.add("=== новый сеанс, режим " + mode + " ===");
        session = new ObdSession(this::createLinks, this);
        session.start();
    }

    /** Вызывается из фонового потока: какие способы связи пробовать по порядку. */
    private List<CarLink> createLinks() throws Exception {
        List<CarLink> list = new ArrayList<>();
        String mode = prefs.getString("mode", "");
        if (mode.equals("usb")) {
            final Context app = getApplicationContext();
            list.add(new SsmLink(() -> UsbCdcPort.open(app), new DtcTable(app), LOG));
        } else if (mode.equals("demo")) {
            list.add(new ElmLink(new DemoTransport()));
        } else if (mode.equals("wifi")) {
            list.add(new ElmLink(new WifiTransport(prefs.getString("ip", "192.168.0.10"), prefs.getInt("port", 35000))));
        } else if (mode.equals("bt")) {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad == null) throw new Exception("в устройстве нет Bluetooth");
            if (!ad.isEnabled()) throw new Exception("Bluetooth выключен");
            BluetoothDevice dev = ad.getRemoteDevice(prefs.getString("mac", ""));
            int type = BluetoothDevice.DEVICE_TYPE_UNKNOWN;
            try {
                type = dev.getType();
            } catch (Exception ignored) {
            }
            boolean bleFirst = prefs.getBoolean("ble", false);
            if (type == BluetoothDevice.DEVICE_TYPE_LE) {
                list.add(new ElmLink(new BleTransport(this, dev)));
            } else if (type == BluetoothDevice.DEVICE_TYPE_CLASSIC) {
                list.add(new ElmLink(new BtTransport(dev)));
            } else if (bleFirst) {
                list.add(new ElmLink(new BleTransport(this, dev)));
                list.add(new ElmLink(new BtTransport(dev)));
            } else {
                list.add(new ElmLink(new BtTransport(dev)));
                list.add(new ElmLink(new BleTransport(this, dev)));
            }
        }
        return list;
    }

    // ---------- события от сессии (приходят из фонового потока) ----------

    private boolean isCurrent(ObdSession s) {
        return s != null && s == session;
    }

    @Override
    public void onStatus(final String text, final boolean connected) {
        final ObdSession s = (ObdSession) Thread.currentThread();
        runOnUiThread(() -> {
            if (!isCurrent(s)) return;
            LOG.add("СТАТУС: " + text);
            status.setText(text);
            status.setTextColor(connected ? 0xFF81C784 : MUTED);
            if (!connected) {
                rpm.clear();
                speed.clear();
                aux.clear();
                for (Tile t : tiles.values()) t.value.setText("—");
            }
        });
    }

    @Override
    public void onConnected(final CarLink link) {
        final ObdSession s = (ObdSession) Thread.currentThread();
        runOnUiThread(() -> {
            if (!isCurrent(s)) return;
            setAux(link.has(Ids.BOOST) ? Ids.BOOST : Ids.COOLANT);
            buildTiles(link);
        });
    }

    @Override
    public void onValue(final int id, final double value, final String unitHint) {
        final ObdSession s = (ObdSession) Thread.currentThread();
        runOnUiThread(() -> {
            if (!isCurrent(s)) return;
            if (id == Ids.RPM) {
                rpm.setValue((float) value);
                return;
            }
            if (id == Ids.SPEED) {
                speed.setValue((float) value);
                return;
            }
            if (id == auxId) {
                aux.setValue((float) value);
                return;
            }
            Tile t = tiles.get(id);
            if (t == null) return;
            t.value.setText(String.format(Locale.US, "%." + t.decimals + "f", value));
            if (unitHint != null) t.unit.setText(unitHint);
            if (id == Ids.COOLANT) t.value.setTextColor(value >= 108 ? 0xFFFF5252 : 0xFFFFFFFF);
            if (id == Ids.ATF) t.value.setTextColor(value >= 120 ? 0xFFFF5252 : 0xFFFFFFFF);
            if (id == Ids.KNOCK) t.value.setTextColor(value <= -3 ? 0xFFFF5252 : 0xFFFFFFFF);
            if (id == Ids.VOLTAGE) {
                t.value.setTextColor(value < 11.8 || value > 15.0 ? 0xFFFF5252 : 0xFFFFFFFF);
            }
        });
    }

    @Override
    public void onDtc(final List<String> codes, final String error, final String clearWarning) {
        final ObdSession s = (ObdSession) Thread.currentThread();
        runOnUiThread(() -> {
            if (!isCurrent(s) || isFinishing()) return;
            if (codes == null) {
                toast("Не удалось прочитать ошибки: " + error);
                return;
            }
            AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Ошибки двигателя");
            if (codes.isEmpty()) {
                b.setMessage("Ошибок нет.");
            } else {
                StringBuilder sb = new StringBuilder();
                for (String c : codes) sb.append(c).append("\n\n");
                b.setMessage(sb.toString().trim());
                b.setNeutralButton("Сбросить ошибки", (d, w) -> confirmClear(clearWarning));
            }
            b.setPositiveButton("Закрыть", null).show();
        });
    }

    private void confirmClear(String warning) {
        new AlertDialog.Builder(this)
                .setTitle("Сбросить ошибки?")
                .setMessage(warning)
                .setPositiveButton("Сбросить", (d, w) -> {
                    if (session != null && session.isConnected()) session.requestClear();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ---------- журнал и «О программе» ----------

    private void saveLog() {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "obd-panel-" + stamp + ".txt";
        final String text = "OBD Панель 1.1, " + Build.MANUFACTURER + " " + Build.MODEL + ", Android "
                + Build.VERSION.RELEASE + ", режим " + prefs.getString("mode", "-") + "\n" + LOG.dump();
        String where = null;
        try {
            byte[] bytes = text.getBytes("UTF-8");
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os != null) os.write(bytes);
                    }
                    where = "папка «Загрузки», файл " + name;
                }
            }
            if (where == null) {
                File f = new File(getExternalFilesDir(null), name);
                try (FileOutputStream os = new FileOutputStream(f)) {
                    os.write(bytes);
                }
                where = f.getAbsolutePath();
            }
        } catch (Exception e) {
            where = null;
        }
        new AlertDialog.Builder(this)
                .setTitle("Журнал обмена")
                .setMessage(where != null ? "Сохранён: " + where : "Сохранить файл не удалось, но журнал можно отправить.")
                .setPositiveButton("Отправить", (d, w) -> {
                    // через Intent проходит не больше ~1 МБ, берём конец журнала
                    String tail = text.length() > 150000 ? text.substring(text.length() - 150000) : text;
                    Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "Журнал OBD Панели").putExtra(Intent.EXTRA_TEXT, tail);
                    try {
                        startActivity(Intent.createChooser(send, "Отправить журнал"));
                    } catch (Exception e) {
                        toast("Нет приложения для отправки");
                    }
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("OBD Панель 1.1")
                .setMessage("Приборы автомобиля на экране магнитолы.\n\n"
                        + "Subaru: протокол SSM через Tactrix OpenPort 2.0 по USB.\n"
                        + "Другие автомобили: стандартный OBD-II через ELM327 (Bluetooth, Wi-Fi).\n\n"
                        + "Обмен с OpenPort 2.0, адреса и таблицы кодов Subaru взяты из открытого проекта "
                        + "Subaru SSM Dashboard (github.com/surtaeff/subaru-ssm-dashboard), а также RomRaider и FreeSSM.\n\n"
                        + "Программа распространяется по лицензии GNU GPL версии 3, без каких-либо гарантий.")
                .setPositiveButton("Закрыть", null)
                .show();
    }

    @Override
    public void onCleared(final boolean ok) {
        runOnUiThread(() -> toast(ok ? "Ошибки сброшены" : "ЭБУ не подтвердил сброс"));
    }

    private void onDtcClick() {
        if (session == null || !session.isConnected()) {
            toast("Сначала подключитесь к автомобилю");
            return;
        }
        toast("Читаю ошибки…");
        session.requestDtc();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ---------- выбор подключения ----------

    private void showConnectionDialog() {
        String[] items = {"OpenPort 2.0 по USB (Subaru)", "ELM327 по Bluetooth", "ELM327 по Wi-Fi",
                "Демо-режим (без автомобиля)"};
        new AlertDialog.Builder(this)
                .setTitle("Как подключиться к автомобилю?")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        prefs.edit().putString("mode", "usb").apply();
                        startSession();
                    } else if (which == 1) {
                        showBtPicker();
                    } else if (which == 2) {
                        showWifiDialog();
                    } else {
                        prefs.edit().putString("mode", "demo").apply();
                        startSession();
                    }
                })
                .show();
    }

    private void showWifiDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        box.setPadding(p, dp(8), p, 0);
        TextView hint = new TextView(this);
        hint.setText("Сначала подключите магнитолу к Wi-Fi сети адаптера (в настройках Wi-Fi). "
                + "Адрес ниже подходит большинству адаптеров.");
        box.addView(hint);
        final EditText ip = new EditText(this);
        ip.setHint("IP-адрес");
        ip.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ip.setText(prefs.getString("ip", "192.168.0.10"));
        box.addView(ip);
        final EditText port = new EditText(this);
        port.setHint("Порт");
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setText(String.valueOf(prefs.getInt("port", 35000)));
        box.addView(port);
        new AlertDialog.Builder(this)
                .setTitle("Wi-Fi адаптер")
                .setView(box)
                .setPositiveButton("Подключить", (d, w) -> {
                    int portNum = 35000;
                    try {
                        portNum = Integer.parseInt(port.getText().toString().trim());
                    } catch (NumberFormatException ignored) {
                    }
                    String host = ip.getText().toString().trim();
                    if (host.isEmpty()) host = "192.168.0.10";
                    prefs.edit().putString("mode", "wifi").putString("ip", host).putInt("port", portNum).apply();
                    startSession();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private String[] btPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private boolean hasBtPermissions() {
        for (String p : btPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_BT) return;
        // На Android 11 и старше геолокация нужна только для поиска новых устройств,
        // со списком уже сопряжённых можно работать и без неё.
        if (hasBtPermissions() || Build.VERSION.SDK_INT < 31) showBtPicker(true);
        else toast("Без разрешения на Bluetooth подключиться не получится");
    }

    private void showBtPicker() {
        showBtPicker(false);
    }

    private void showBtPicker(boolean afterRequest) {
        if (!hasBtPermissions() && !afterRequest) {
            requestPermissions(btPermissions(), REQ_BT);
            return;
        }
        final BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null) {
            toast("В этом устройстве нет Bluetooth");
            return;
        }
        if (!ad.isEnabled()) {
            toast("Включите Bluetooth в настройках магнитолы");
            return;
        }

        final List<String> labels = new ArrayList<>();
        final List<String> macs = new ArrayList<>();
        final List<Boolean> viaBle = new ArrayList<>();
        final ArrayAdapter<String> list = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels);

        try {
            Set<BluetoothDevice> bonded = ad.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) addDevice(d, false, "сопряжён", labels, macs, viaBle, list);
            }
        } catch (Exception ignored) {
        }

        final BroadcastReceiver found = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d != null) addDevice(d, false, "найден", labels, macs, viaBle, list);
            }
        };
        final ScanCallback leFound = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                BluetoothDevice d = result.getDevice();
                if (d != null) addDevice(d, true, "найден, BLE", labels, macs, viaBle, list);
            }
        };

        boolean canScan = hasBtPermissions();
        boolean registered = false;
        BluetoothLeScanner scanner = null;
        if (canScan) {
            try {
                IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(found, f, Context.RECEIVER_EXPORTED);
                else registerReceiver(found, f);
                registered = true;
                ad.startDiscovery();
            } catch (Exception ignored) {
            }
            try {
                scanner = ad.getBluetoothLeScanner();
                if (scanner != null) scanner.startScan(leFound);
            } catch (Exception ignored) {
                scanner = null;
            }
        }
        final boolean wasRegistered = registered;
        final BluetoothLeScanner leScanner = scanner;

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(canScan ? "Выберите адаптер (идёт поиск…)" : "Выберите адаптер")
                .setAdapter(list, (d, which) -> {
                    prefs.edit().putString("mode", "bt")
                            .putString("mac", macs.get(which))
                            .putBoolean("ble", viaBle.get(which)).apply();
                    startSession();
                })
                .setNegativeButton("Отмена", null)
                .create();
        dlg.setOnDismissListener(d -> {
            try {
                ad.cancelDiscovery();
            } catch (Exception ignored) {
            }
            try {
                if (leScanner != null) leScanner.stopScan(leFound);
            } catch (Exception ignored) {
            }
            try {
                if (wasRegistered) unregisterReceiver(found);
            } catch (Exception ignored) {
            }
        });
        dlg.show();
        if (labels.isEmpty() && !canScan) {
            toast("Сопряжённых устройств нет. Сначала добавьте адаптер в настройках Bluetooth магнитолы.");
        }
    }

    private void addDevice(BluetoothDevice d, boolean ble, String note, List<String> labels,
                           List<String> macs, List<Boolean> viaBle, ArrayAdapter<String> list) {
        String mac = d.getAddress();
        if (mac == null || macs.contains(mac)) return;
        String name = null;
        try {
            name = d.getName();
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) {
            if (ble) return; // безымянные BLE-маячки вокруг только засоряют список
            name = "Без имени";
        }
        macs.add(mac);
        viaBle.add(ble);
        labels.add(name + "\n" + mac + " · " + note);
        list.notifyDataSetChanged();
    }
}
