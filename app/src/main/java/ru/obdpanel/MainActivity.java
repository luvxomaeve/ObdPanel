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
import android.media.AudioManager;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;
import android.widget.CheckBox;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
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

    private static class Tile {
        LinearLayout box;
        TextView value, unit;
        int decimals;
        boolean alarm;
    }

    private SharedPreferences prefs;
    private TextView status;
    /** Три стрелочных прибора (слева, в центре, справа) и что на каждом сейчас показано. */
    private NeedleGauge[] dial = new NeedleGauge[3];
    private int[] dialId = {Ids.SPEED, Ids.RPM, Ids.BOOST};
    /** Раскладка приборов: "3h" (3 в ряд, по умолчанию), "4h", "4v" (сетка 2×2), "6v" (сетка 2×3). */
    private String layoutMode = "3h";
    /** Параметры для 4-го и дальше прибора (слоты 3+), когда раскладка шире трёх. */
    private final int[] extraDialIds = {Ids.AFR, Ids.OIL_TEMP, Ids.ATF};
    private Profiles profiles;
    private Button profileBtn;

    // предупреждение о неисправностях
    private TextView faultBanner;
    private List<String> faults = new ArrayList<>();
    private long blinkUntil;
    private final Runnable blinker = new Runnable() {
        @Override
        public void run() {
            if (System.currentTimeMillis() > blinkUntil || faultBanner.getVisibility() != View.VISIBLE) {
                faultBanner.setAlpha(1f);
                return;
            }
            faultBanner.setAlpha(faultBanner.getAlpha() > 0.6f ? 0.25f : 1f);
            handler.postDelayed(this, 420);
        }
    };

    // графики
    private final History history = new History();
    private final GraphView[] graph = new GraphView[4];
    private final int[] graphId = {Ids.RPM, Ids.BOOST, Ids.AFR, Ids.COOLANT};
    private LinearLayout gaugesBox, graphsBox;
    private LinearLayout root;

    // ---------- запись экрана приборов в видеофайл ----------
    private MediaCodec recEncoder;
    private Surface recSurface;
    private MediaMuxer recMuxer;
    private int recTrackIndex = -1;
    private boolean recMuxerStarted;
    private boolean recording;
    private int recW, recH;
    private String recOutPath;
    private long recStartedAt;
    private Button recBtn;
    private final Runnable recFrameTick = new Runnable() {
        @Override
        public void run() {
            if (!recording) return;
            captureRecordingFrame();
            handler.postDelayed(this, 250);
        }
    };
    private Button graphsBtn, windowBtn;
    private boolean graphMode;
    private int windowIndex;
    private static final long[] WINDOWS = {60000, 300000, 900000};
    private static final String[] WINDOW_NAMES = {"1 мин", "5 мин", "15 мин"};
    private final Runnable graphTick = new Runnable() {
        @Override
        public void run() {
            if (!graphMode) return;
            for (GraphView g : graph) g.invalidate();
            handler.postDelayed(this, 200);
        }
    };

    // прослушивание CAN-шины (поиск ID АБС) — кнопка на верхней панели и живой отсчёт в статусе,
    // чтобы было видно, что идёт запись, не трогая телефон за рулём
    private static final long CAN_SNIFF_MS = 90000;
    private Button canSniffBtn;
    private boolean sniffingCan;
    private long sniffEndAt;
    private final Runnable sniffTick = new Runnable() {
        @Override
        public void run() {
            if (!sniffingCan) return;
            long left = Math.max(0, (sniffEndAt - System.currentTimeMillis() + 999) / 1000);
            status.setText("●  Слушаю CAN-шину — осталось " + left + " с");
            status.setTextColor(0xFFFFC53D);
            if (left <= 0) return; // дальше ждём onSniff() — он сам вернёт обычный статус
            handler.postDelayed(this, 1000);
        }
    };

    private interface Pick {
        void pick(int id);
    }
    private LinearLayout tilesBox;
    private final Map<Integer, Tile> tiles = new HashMap<>();
    private ObdSession session;
    private boolean askedOnce;
    private CarLink lastLink;

    // критические значения
    private Limits limits;
    private Trail trail;
    private TextView banner;
    private final Map<Integer, Double> lastValues = new HashMap<>();
    private boolean muted;
    private boolean zoneColoring;
    private ToneGenerator tone;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable beeper = new Runnable() {
        @Override
        public void run() {
            if (!soundWanted()) return;
            beep();
            handler.postDelayed(this, 6000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("obd", MODE_PRIVATE);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        // чёрный фон с едва заметным светлым пятном по центру — приборы «висят» в глубине
        GradientDrawable back = new GradientDrawable();
        back.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        back.setColors(new int[]{0xFF12161B, 0xFF050607, 0xFF000000});
        back.setGradientCenter(0.5f, 0.38f);
        back.setGradientRadius(getResources().getDisplayMetrics().widthPixels * 0.62f);
        root.setBackground(back);
        NeedleGauge.accent = prefs.getInt("accent", 0xFFFF2D2D);
        NeedleGauge.theme = prefs.getInt("gauge_theme", NeedleGauge.THEME_CHROME);
        NeedleGauge.outerGlow = prefs.getBoolean("outer_glow", false);
        final SharedPreferences lp = getSharedPreferences("limits", MODE_PRIVATE);
        limits = new Limits(new Limits.Store() {
            @Override
            public String get(String key) {
                return lp.getString(key, null);
            }

            @Override
            public void put(String key, String value) {
                lp.edit().putString(key, value).apply();
            }

            @Override
            public void remove(String key) {
                lp.edit().remove(key).apply();
            }
        });
        final SharedPreferences tp = getSharedPreferences("trail", MODE_PRIVATE);
        trail = new Trail(new Trail.Store() {
            @Override
            public String get(String key) {
                return tp.getString(key, null);
            }

            @Override
            public void put(String key, String value) {
                tp.edit().putString(key, value).apply();
            }

            @Override
            public void remove(String key) {
                tp.edit().remove(key).apply();
            }
        });
        profiles = Profiles.parse(prefs.getString("profiles", null));
        zoneColoring = prefs.getBoolean("zone_colors", true);
        layoutMode = prefs.getString("layout_mode", "3h");
        String extraSaved = prefs.getString("extra_dial_ids", null);
        if (extraSaved != null) {
            try {
                String[] parts = extraSaved.split(",");
                for (int i = 0; i < extraDialIds.length && i < parts.length; i++) {
                    extraDialIds[i] = Integer.parseInt(parts[i].trim());
                }
            } catch (NumberFormatException ignored) {
            }
        }
        int pad = dp(8);
        root.setPadding(pad, pad, pad, pad);

        // Верхняя строка: статус и кнопки
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        status = new TextView(this);
        status.setTextColor(MUTED);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        status.setPadding(dp(6), 0, 0, 0);
        status.setMaxLines(2);
        status.setText("●  Адаптер не выбран");
        top.addView(status, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        windowBtn = flatButton("Окно: 1 мин");
        windowBtn.setVisibility(View.GONE);
        windowBtn.setOnClickListener(v -> {
            windowIndex = (windowIndex + 1) % WINDOWS.length;
            windowBtn.setText("Окно: " + WINDOW_NAMES[windowIndex]);
            for (GraphView g : graph) g.setWindow(WINDOWS[windowIndex]);
        });
        top.addView(windowBtn);
        // кнопку "Графики" убрали с верхней панели — переключение теперь в меню "Ещё"
        graphsBtn = flatButton("Графики");
        graphsBtn.setOnClickListener(v -> setGraphMode(!graphMode));
        profileBtn = flatButton("Профиль");
        profileBtn.setOnClickListener(v -> showProfiles());
        top.addView(profileBtn);
        Button dtc = flatButton("Диагностика");
        dtc.setOnClickListener(v -> onDtcClick());
        top.addView(dtc);
        Button conn = flatButton("Подключение");
        conn.setOnClickListener(v -> showConnectionDialog());
        top.addView(conn);
        canSniffBtn = flatButton("CAN АБС");
        canSniffBtn.setOnClickListener(v -> sniffCanBus());
        top.addView(canSniffBtn);
        Button more = flatButton("Ещё");
        more.setOnClickListener(this::showMoreMenu);
        top.addView(more);
        recBtn = flatButton("REC");
        recBtn.setOnClickListener(v -> {
            if (recording) stopRecording();
            else startRecording();
        });
        top.addView(recBtn);
        Button archiveBtn = flatButton("Архив");
        archiveBtn.setOnClickListener(v -> showRecordingsArchive());
        top.addView(archiveBtn);
        Button minBtn = flatButton("—");
        minBtn.setOnClickListener(v -> moveTaskToBack(true));
        top.addView(minBtn);
        Button closeBtn = flatButton("✕");
        closeBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Закрыть программу?")
                .setMessage("Настройки и раскладка уже сохранены — при следующем запуске всё будет как сейчас.")
                .setPositiveButton("Закрыть", (d, w) -> finishAndRemoveTask())
                .setNegativeButton("Отмена", null)
                .show());
        top.addView(closeBtn);
        root.addView(top, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // красная полоса предупреждения: видна, только пока какой-то параметр за критическим значением
        banner = new TextView(this);
        banner.setTextColor(0xFFFFFFFF);
        banner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        banner.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        banner.setGravity(Gravity.CENTER);
        banner.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable bb = new GradientDrawable();
        bb.setColor(0xFFC81E1E);
        bb.setCornerRadius(dp(10));
        banner.setBackground(bb);
        banner.setVisibility(View.GONE);
        banner.setOnClickListener(v -> {
            muted = true;
            handler.removeCallbacks(beeper);
            toast("Звук выключен, пока показания не вернутся в норму");
            refreshAlarms(false);
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bl.setMargins(0, dp(4), 0, 0);
        root.addView(banner, bl);

        // оранжевая полоса: блок управления сообщил о неисправности
        faultBanner = new TextView(this);
        faultBanner.setTextColor(0xFFFFFFFF);
        faultBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        faultBanner.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        faultBanner.setGravity(Gravity.CENTER);
        faultBanner.setMaxLines(2);
        faultBanner.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable fb = new GradientDrawable();
        fb.setColor(0xFFD9480F);
        fb.setCornerRadius(dp(10));
        faultBanner.setBackground(fb);
        faultBanner.setVisibility(View.GONE);
        faultBanner.setOnClickListener(v -> {
            blinkUntil = 0;
            faultBanner.setAlpha(1f);
            new AlertDialog.Builder(this).setTitle("Неисправности")
                    .setView(dtcListView(faults))
                    .setNeutralButton("Диагностика", (d, w) -> onDtcClick())
                    .setPositiveButton("Закрыть", null).show();
        });
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fl.setMargins(0, dp(4), 0, 0);
        root.addView(faultBanner, fl);

        // Основная часть: сверху стрелочные приборы (раскладка настраивается), снизу плитки
        gaugesBox = new LinearLayout(this);
        gaugesBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(gaugesBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.9f));
        rebuildGauges();

        tilesBox = new LinearLayout(this);
        tilesBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(tilesBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // экран графиков: четыре графика сеткой 2×2, показывается вместо приборов
        graphsBox = new LinearLayout(this);
        graphsBox.setOrientation(LinearLayout.VERTICAL);
        graphsBox.setVisibility(View.GONE);
        String saved = prefs.getString("graphs", "");
        String[] parts = saved.split(",");
        for (int i = 0; i < 4 && i < parts.length; i++) {
            try {
                graphId[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException ignored) {
            }
        }
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int k = 0; k < 2; k++) {
                final int slot = r * 2 + k;
                graph[slot] = new GraphView(this);
                graph[slot].setOnLongClickListener(v -> {
                    chooseParam("Что показывать на этом графике", id -> {
                        graphId[slot] = id;
                        prefs.edit().putString("graphs", graphId[0] + "," + graphId[1] + "," + graphId[2] + "," + graphId[3]).apply();
                        bindGraphs();
                    });
                    return true;
                });
                LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
                gp.setMargins(dp(4), dp(4), dp(4), dp(4));
                row.addView(graph[slot], gp);
            }
            graphsBox.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        root.addView(graphsBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 2.9f));

        setContentView(root);
        applyProfile(null);
        bindGraphs();
    }

    /** Текст пункта меню «Ещё», может зависеть от текущего состояния настройки. */
    private interface MoreLabel {
        String get();
    }

    /**
     * Меню «Ещё»: своё всплывающее окно вместо системного PopupMenu. Системное меню закрывается
     * при любом нажатии пункта — неудобно, когда подряд переключаешь несколько галочек (цвет,
     * подсветку, цветовые зоны и т.п.), каждый раз открывая «Ещё» заново. Теперь пункт-переключатель
     * (галочка вкл/выкл) просто обновляет свою подпись и оставляет список открытым; пункт, который
     * реально уводит в отдельный экран/диалог («Критические значения», «Раскладка приборов» и т.п.),
     * закрывает список, как и раньше.
     */
    private void showMoreMenu(View anchor) {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(0xFF14181D);
        box.setPadding(0, dp(6), 0, dp(6));

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);

        final PopupWindow pw = new PopupWindow(scroll, dp(320), LinearLayout.LayoutParams.WRAP_CONTENT, true);
        pw.setOutsideTouchable(true);
        pw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF14181D));
        try {
            pw.setElevation(dp(10));
        } catch (Throwable ignored) {
            // setElevation появился не во всех версиях API — не критично, если недоступен
        }

        moreRow(box, pw, "Дизайн приборной панели", false, this::pickGaugeDesign);
        moreRow(box, pw, () -> graphMode ? "Показать приборы" : "Показать графики", false, () -> setGraphMode(!graphMode));
        moreRow(box, pw, "Раскладка приборов", false, this::pickLayout);
        moreRow(box, pw, "Плитки на экране", false, this::showTilePicker);
        moreRow(box, pw, "Критические значения", false, this::showLimitsList);
        moreRow(box, pw, "Сбросить ЭБУ (коды/адаптации)", false, this::resetEcuStandalone);
        moreRow(box, pw, "Поиск блоков на шине (АБС и др.)", false, this::probeOtherUnits);
        moreRow(box, pw, "Прослушать CAN-шину (ищем ID АБС)", false, this::sniffCanBus);
        moreRow(box, pw, () -> prefs.getBoolean("dtc_auto", false)
                ? "Следить за ошибками: включено" : "Следить за ошибками: выключено", true, this::toggleAutoDtc);
        moreRow(box, pw, "Цвет подсветки и стрелки", false, this::pickAccent);
        moreRow(box, pw, () -> NeedleGauge.outerGlow
                ? "Подсветка вокруг прибора: включена" : "Подсветка вокруг прибора: выключена", true, this::toggleOuterGlow);
        moreRow(box, pw, () -> zoneColoring
                ? "Цветовые зоны (холодно/норма/крит.): включено" : "Цветовые зоны (холодно/норма/крит.): выключено",
                true, this::toggleZoneColoring);
        moreRow(box, pw, "Шлейф прогрева: по приборам", false, this::showTrailPicker);
        moreRow(box, pw, "Шлейф прогрева: вид и цвета", false, this::showTrailStyle);
        moreRow(box, pw, "Сохранить журнал обмена", false, this::saveLog);
        moreRow(box, pw, "Сохранить запись параметров", false, this::saveRecording);
        moreRow(box, pw, () -> prefs.getString("log_tree_uri", null) != null
                ? "Папка для логов (флешка): выбрана" : "Папка для логов (флешка): не выбрана", false, this::pickLogFolder);
        moreRow(box, pw, "Архив записей (REC)", false, this::showRecordingsArchive);
        moreRow(box, pw, "О программе", false, this::showAbout);

        pw.showAsDropDown(anchor);
    }

    private void moreRow(LinearLayout box, PopupWindow pw, String fixedLabel, boolean keepOpen, Runnable action) {
        moreRow(box, pw, () -> fixedLabel, keepOpen, action);
    }

    /** Один пункт меню «Ещё». {@code keepOpen} — true для переключателей (вкл/выкл), false для того, что уводит в отдельный экран. */
    private void moreRow(LinearLayout box, final PopupWindow pw, final MoreLabel label, final boolean keepOpen, final Runnable action) {
        final TextView row = new TextView(this);
        row.setText(label.get());
        row.setTextColor(0xFFE6ECF2);
        row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        row.setPadding(dp(20), dp(13), dp(20), dp(13));
        row.setOnClickListener(v -> {
            action.run();
            if (keepOpen) row.setText(label.get());
            else pw.dismiss();
        });
        box.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        View div = new View(this);
        div.setBackgroundColor(0xFF262F38);
        box.addView(div, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
    }

    private void pickAccent() {
        // Цвет подсветки колец/цифр и стрелки — не зависит от дизайна панели (см. pickGaugeDesign).
        final String[] names = {"Красный", "Янтарный", "Голубой", "Зелёный", "Белый",
                "Фиолетовый", "Бирюзовый", "Оранжевый", "Розовый"};
        final int[] colors = {0xFFFF2D2D, 0xFFFF9A1F, 0xFF2DB4FF, 0xFF39E27D, 0xFFE6F0FF,
                0xFFB06BFF, 0xFF2DE0C7, 0xFFFF7A1E, 0xFFFF5FA8};
        new AlertDialog.Builder(this)
                .setTitle("Цвет подсветки и стрелки")
                .setItems(names, (d, which) -> {
                    NeedleGauge.accent = colors[which];
                    prefs.edit().putInt("accent", colors[which]).apply();
                    for (NeedleGauge g : dial) g.invalidate();
                    buildTiles(lastLink);
                })
                .show();
    }

    /** Выбор дизайна приборной панели: ободок и фон циферблата (цвет подсветки — отдельно, pickAccent). */
    private void pickGaugeDesign() {
        final String[] names = {"Хром-неон (как сейчас)", "Defi — чёрный плоский ободок",
                "Medusa — карбон, оранжевый акцент", "Фирменная — красный ободок", "Фирменная — белый ободок"};
        int cur = NeedleGauge.theme;
        new AlertDialog.Builder(this)
                .setTitle("Дизайн приборной панели")
                .setSingleChoiceItems(names, cur, (d, which) -> {
                    NeedleGauge.theme = which;
                    prefs.edit().putInt("gauge_theme", which).apply();
                    if (which == NeedleGauge.THEME_MEDUSA) {
                        NeedleGauge.accent = 0xFFFF7A1E;
                        prefs.edit().putInt("accent", NeedleGauge.accent).apply();
                    }
                    for (NeedleGauge g : dial) g.invalidate();
                    buildTiles(lastLink);
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    /** Фон плитки: тёмная панель с короткой светящейся чертой цвета подсветки сверху. */
    private Drawable tileBackground() {
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF161D24, 0xFF07090B, (NeedleGauge.accent & 0x00FFFFFF) | 0x18000000});
        bg.setStroke(dp(1), 0xFF262F38);
        bg.setCornerRadius(dp(10));
        GradientDrawable glow = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{NeedleGauge.accent & 0x00FFFFFF, NeedleGauge.accent, NeedleGauge.accent & 0x00FFFFFF});
        LayerDrawable ld = new LayerDrawable(new Drawable[]{bg, glow});
        ld.setLayerGravity(1, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        ld.setLayerHeight(1, dp(2));
        ld.setLayerWidth(1, dp(110));
        return ld;
    }

    /** Плоская кнопка с тонкой рамкой — без системной «подушки». */
    private Button flatButton(String title) {
        Button b = new Button(this);
        b.setText(title);
        b.setAllCaps(true);
        b.setTextColor(0xFFE6EDF3);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        b.setLetterSpacing(0.08f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF0E1216);
        bg.setStroke(dp(1), 0xFF2A323A);
        bg.setCornerRadius(dp(6));
        b.setBackground(bg);
        b.setStateListAnimator(null);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(16), dp(9), dp(16), dp(9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(8), 0, 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Переключает экран между приборами и графиками. */
    private void setGraphMode(boolean on) {
        graphMode = on;
        gaugesBox.setVisibility(on ? View.GONE : View.VISIBLE);
        tilesBox.setVisibility(on ? View.GONE : View.VISIBLE);
        graphsBox.setVisibility(on ? View.VISIBLE : View.GONE);
        windowBtn.setVisibility(on ? View.VISIBLE : View.GONE);
        profileBtn.setVisibility(on ? View.GONE : View.VISIBLE);
        graphsBtn.setText(on ? "Приборы" : "Графики");
        handler.removeCallbacks(graphTick);
        if (on) {
            bindGraphs();
            handler.post(graphTick);
        }
    }

    /** Привязывает каждый график к его параметру, истории и критическим значениям. */
    private void bindGraphs() {
        for (int i = 0; i < 4; i++) {
            if (graph[i] == null) continue;
            int id = graphId[i];
            graph[i].bind(Params.get(id), history.get(id), limits.hi(id), limits.lo(id),
                    lastLink == null || lastLink.has(id));
        }
    }

    private float zoneOf(Params.P q) {
        return zone(q.id, Float.isNaN(q.zone) ? Float.MAX_VALUE : q.zone);
    }

    private Profiles.Has has(final CarLink link) {
        return link == null ? null : link::has;
    }

    private void saveProfiles() {
        prefs.edit().putString("profiles", profiles.serialize()).apply();
    }

    // ---------- раскладка приборов (3/4/6, горизонтально/сеткой) ----------

    private int layoutCount() {
        switch (layoutMode) {
            case "4h":
            case "4v":
                return 4;
            case "6v":
                return 6;
            default:
                return 3;
        }
    }

    private int layoutCols() {
        switch (layoutMode) {
            case "4h":
                return 4;
            case "4v":
            case "6v":
                return 2;
            default:
                return 3;
        }
    }

    /** Пересоздаёт сами View приборов под текущую раскладку (вызывается при смене раскладки). */
    private void rebuildGauges() {
        gaugesBox.removeAllViews();
        int n = layoutCount(), cols = layoutCols();
        dial = new NeedleGauge[n];
        dialId = new int[n];
        int rows = (n + cols - 1) / cols;
        int idx = 0;
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int c = 0; c < cols && idx < n; c++, idx++) {
                final int slot = idx;
                NeedleGauge g = new NeedleGauge(this);
                dial[slot] = g;
                installDialDrag(slot);
                // в классической раскладке из трёх приборов центральный крупнее боковых
                float weight = (n == 3 && slot == 1) ? 1.18f : 1f;
                row.addView(g, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight));
            }
            gaugesBox.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        android.view.ViewGroup.LayoutParams lp = gaugesBox.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).weight = 1.3f + 0.6f * rows;
            gaugesBox.setLayoutParams(lp);
        }
    }

    /** Полный список параметров под текущую раскладку: первые три — как в профиле, остальные — "дополнительные". */
    private int[] fullDialIds(CarLink link) {
        int n = dial.length;
        int[] base = profiles.dials(has(link));
        int[] out = new int[n];
        for (int i = 0; i < Math.min(3, n); i++) out[i] = base[i];
        for (int i = 3; i < n; i++) out[i] = extraDialIds[i - 3];
        return out;
    }

    /** Меняет параметр на приборе (первые три — через профиль, остальные — отдельным списком). */
    private void setDialId(int slot, int id) {
        if (slot < 3) {
            profiles.setDial(slot, id);
            saveProfiles();
        } else {
            extraDialIds[slot - 3] = id;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < extraDialIds.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(extraDialIds[i]);
            }
            prefs.edit().putString("extra_dial_ids", sb.toString()).apply();
        }
    }

    /** Открывает выбор раскладки приборов — 3/4/6 штук, в ряд или сеткой. */
    private void pickLayout() {
        String[] names = {"3 прибора, горизонтально", "4 прибора, горизонтально",
                "4 прибора, сеткой 2×2", "6 приборов, сеткой 2×3"};
        final String[] modes = {"3h", "4h", "4v", "6v"};
        int cur = 0;
        for (int i = 0; i < modes.length; i++) if (modes[i].equals(layoutMode)) cur = i;
        new AlertDialog.Builder(this)
                .setTitle("Раскладка приборов")
                .setSingleChoiceItems(names, cur, (d, which) -> {
                    layoutMode = modes[which];
                    prefs.edit().putString("layout_mode", layoutMode).apply();
                    rebuildGauges();
                    applyProfile(lastLink);
                    d.dismiss();
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    /** Раскладывает экран по текущему профилю и раскладке: приборы и плитки. */
    private void applyProfile(CarLink link) {
        lastLink = link;
        int[] d = fullDialIds(link);
        for (int i = 0; i < dial.length; i++) {
            dialId[i] = d[i];
            Params.P q = Params.get(d[i]);
            dial[i].configure(q.dial, q.unit, q.min, q.max, q.major, q.minor, q.div, q.labelDec, q.dec, zoneOf(q));
            dial[i].setZoneMode(zoneColoring, q.cold);
            dial[i].configureWarm(trail.enabled(q.id), trail.cold(q), trail.ready(q), trail.style(),
                    trail.coldColor(), trail.midColor(), trail.readyColor(), trail.intensity());
        }
        buildTiles(link);
        profileBtn.setText("Профиль: " + profiles.cur().name);
        // сразу показываем то, что уже известно, не дожидаясь следующего опроса
        for (Map.Entry<Integer, Double> e : new ArrayList<>(lastValues.entrySet())) {
            show(e.getKey(), e.getValue(), null);
        }
    }

    /** Строит сетку плиток текущего профиля. */
    private void buildTiles(CarLink link) {
        lastLink = link;
        tilesBox.removeAllViews();
        tiles.clear();
        List<Integer> shown = profiles.tiles(has(link));
        int n = shown.size();
        int cols = n <= 6 ? Math.max(1, n) : (n + 1) / 2;
        LinearLayout row = null;
        for (int i = 0; i < n; i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                tilesBox.addView(row, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            }
            final int tileId = shown.get(i);
            Params.P q = Params.get(tileId);
            Tile tile = makeTile(q.name, q.unit, q.dec);
            tiles.put(tileId, tile);
            installTileDrag(tileId);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            int m = dp(4);
            lp.setMargins(m, m, m, m);
            row.addView(tile.box, lp);
        }
        // добиваем последний ряд пустыми ячейками, чтобы плитки были одной ширины
        if (row != null) {
            for (int i = n; i % cols != 0; i++) {
                row.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1f));
            }
        }
    }

    // ---------- профили и выбор параметров ----------

    /** Список параметров на выбор: всё, что отдаёт эта машина (или вообще всё, пока она не подключена). */
    private void chooseParam(String title, final Pick pick) {
        final List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Params.P q : Params.ALL) {
            if (lastLink != null && !lastLink.has(q.id)) continue;
            ids.add(q.id);
            names.add(q.unit.isEmpty() ? q.name : q.name + ", " + q.unit);
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(names.toArray(new String[0]), (d, which) -> pick.pick(ids.get(which)))
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void slotMenu(final int slot) {
        String[] items = {"Заменить параметр", "Критическое значение"};
        new AlertDialog.Builder(this)
                .setTitle(Params.get(dialId[slot]).name)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        chooseParam("Что показывать на этом приборе", id -> {
                            setDialId(slot, id);
                            applyProfile(lastLink);
                        });
                    } else {
                        editLimit(dialId[slot]);
                    }
                })
                .show();
    }

    private void tileMenu(final int tileId) {
        String[] items = {"Заменить параметр", "Критическое значение", "Убрать плитку"};
        new AlertDialog.Builder(this)
                .setTitle(Params.get(tileId).name)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        chooseParam("Что показывать на этой плитке", id -> {
                            profiles.replaceTile(has(lastLink), tileId, id);
                            saveProfiles();
                            applyProfile(lastLink);
                        });
                    } else if (which == 1) {
                        editLimit(tileId);
                    } else {
                        profiles.removeTile(has(lastLink), tileId);
                        saveProfiles();
                        applyProfile(lastLink);
                    }
                })
                .show();
    }

    // ---------- перетаскивание приборов и плиток пальцем, для обмена местами ----------

    /** Зажал прибор и потянул в сторону — он меняется местами с тем, к которому ближе всего отпустили палец. */
    /**
     * Перетаскивание прибора + замена параметра по долгому нажатию — в ОДНОМ обработчике касаний.
     * Раньше долгое нажатие висело на отдельном {@code OnLongClickListener}, который срабатывал
     * по своему таймеру независимо от перетаскивания: если палец чуть сдвигался, но ещё не успевал
     * превысить порог сдвига к моменту срабатывания таймера долгого нажатия, одновременно открывалось
     * меню «Что показывать» И проходил свап — отсюда «двигаются, но не фиксируются». Теперь долгое
     * нажатие — это такой же ручной таймер внутри обработчика, который отменяется, как только
     * распознано перетаскивание, поэтому одновременно сработать оба не могут.
     */
    private void installDialDrag(final int slot) {
        final NeedleGauge v = dial[slot];
        final float[] start = new float[2];
        final boolean[] dragging = {false};
        final int slop = (int) (android.view.ViewConfiguration.get(this).getScaledTouchSlop() * 1.5f);
        final int longPressMs = android.view.ViewConfiguration.getLongPressTimeout();
        final Runnable longPress = () -> {
            if (!dragging[0]) slotMenu(slot);
        };
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    start[0] = ev.getRawX();
                    start[1] = ev.getRawY();
                    dragging[0] = false;
                    view.removeCallbacks(longPress);
                    view.postDelayed(longPress, longPressMs);
                    break;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - start[0], dy = ev.getRawY() - start[1];
                    if (!dragging[0] && Math.hypot(dx, dy) > slop) {
                        dragging[0] = true;
                        view.removeCallbacks(longPress);
                    }
                    if (dragging[0]) {
                        view.setTranslationX(dx);
                        view.setTranslationY(dy);
                        view.setAlpha(0.6f);
                        view.bringToFront();
                    }
                    break;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    view.removeCallbacks(longPress);
                    if (dragging[0]) {
                        view.animate().translationX(0).translationY(0).alpha(1f).setDuration(150).start();
                        int target = nearestDialSlot(slot, ev.getRawX(), ev.getRawY());
                        if (target != slot) swapDials(slot, target);
                        else toast("Недостаточно сдвинули — ничего не поменял");
                    }
                    dragging[0] = false;
                    break;
                default:
                    break;
            }
            return true;
        });
    }

    private int nearestDialSlot(int exclude, float rawX, float rawY) {
        int best = exclude;
        float bestD = Float.MAX_VALUE;
        int[] loc = new int[2];
        for (int i = 0; i < dial.length; i++) {
            if (i == exclude) continue;
            dial[i].getLocationOnScreen(loc);
            float cx = loc[0] + dial[i].getWidth() / 2f, cy = loc[1] + dial[i].getHeight() / 2f;
            float d = (float) Math.hypot(cx - rawX, cy - rawY);
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    private void swapDials(int a, int b) {
        String nameA = Params.get(dialId[a]).name, nameB = Params.get(dialId[b]).name;
        int idA = dialId[a], idB = dialId[b];
        setDialId(a, idB);
        setDialId(b, idA);
        applyProfile(lastLink);
        toast("Поменял местами: «" + nameA + "» ↔ «" + nameB + "»");
    }

    /** То же самое для плиток: зажал и перетащил — меняется местами с ближайшей плиткой под пальцем. */
    /** Перетаскивание плитки + замена параметра по долгому нажатию, в одном обработчике — см. installDialDrag. */
    private void installTileDrag(final int tileId) {
        final Tile t = tiles.get(tileId);
        if (t == null) return;
        final View v = t.box;
        final float[] start = new float[2];
        final boolean[] dragging = {false};
        final int slop = (int) (android.view.ViewConfiguration.get(this).getScaledTouchSlop() * 1.5f);
        final int longPressMs = android.view.ViewConfiguration.getLongPressTimeout();
        final Runnable longPress = () -> {
            if (!dragging[0]) tileMenu(tileId);
        };
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    start[0] = ev.getRawX();
                    start[1] = ev.getRawY();
                    dragging[0] = false;
                    view.removeCallbacks(longPress);
                    view.postDelayed(longPress, longPressMs);
                    break;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - start[0], dy = ev.getRawY() - start[1];
                    if (!dragging[0] && Math.hypot(dx, dy) > slop) {
                        dragging[0] = true;
                        view.removeCallbacks(longPress);
                    }
                    if (dragging[0]) {
                        view.setTranslationX(dx);
                        view.setTranslationY(dy);
                        view.setAlpha(0.6f);
                        view.bringToFront();
                    }
                    break;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    view.removeCallbacks(longPress);
                    if (dragging[0]) {
                        view.animate().translationX(0).translationY(0).alpha(1f).setDuration(150).start();
                        swapTileAt(tileId, ev.getRawX(), ev.getRawY());
                    }
                    dragging[0] = false;
                    break;
                default:
                    break;
            }
            return true;
        });
    }

    private void swapTileAt(int tileId, float rawX, float rawY) {
        int target = -1;
        float bestD = Float.MAX_VALUE;
        int[] loc = new int[2];
        for (Map.Entry<Integer, Tile> e : tiles.entrySet()) {
            if (e.getKey() == tileId) continue;
            View b = e.getValue().box;
            b.getLocationOnScreen(loc);
            float cx = loc[0] + b.getWidth() / 2f, cy = loc[1] + b.getHeight() / 2f;
            float d = (float) Math.hypot(cx - rawX, cy - rawY);
            if (d < bestD) {
                bestD = d;
                target = e.getKey();
            }
        }
        if (target < 0) return;
        List<Integer> order = new ArrayList<>(profiles.tiles(has(lastLink)));
        int ia = order.indexOf(tileId), ib = order.indexOf(target);
        if (ia < 0 || ib < 0) return;
        String nameA = Params.get(tileId).name, nameB = Params.get(target).name;
        java.util.Collections.swap(order, ia, ib);
        profiles.setTiles(order);
        saveProfiles();
        applyProfile(lastLink);
        toast("Поменял местами: «" + nameA + "» ↔ «" + nameB + "»");
    }

    /** Галочки: какие параметры выводить плитками в текущем профиле. */
    private void showTilePicker() {
        final List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<Integer> now = profiles.tiles(has(lastLink));
        for (Params.P q : Params.ALL) {
            if (lastLink != null && !lastLink.has(q.id)) continue;
            ids.add(q.id);
            names.add(q.unit.isEmpty() ? q.name : q.name + ", " + q.unit);
        }
        final boolean[] checked = new boolean[ids.size()];
        for (int i = 0; i < checked.length; i++) checked[i] = now.contains(ids.get(i));
        new AlertDialog.Builder(this)
                .setTitle("Плитки профиля «" + profiles.cur().name + "»")
                .setMultiChoiceItems(names.toArray(new String[0]), checked, (d, which, on) -> checked[which] = on)
                .setPositiveButton("Готово", (d, w) -> {
                    List<Integer> picked = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) picked.add(ids.get(i));
                    if (picked.size() > Profiles.MAX_TILES) {
                        toast("На экран помещается не больше " + Profiles.MAX_TILES + " плиток — лишние не показаны");
                    }
                    profiles.setTiles(picked);
                    saveProfiles();
                    applyProfile(lastLink);
                })
                .setNeutralButton("Подобрать автоматически", (d, w) -> {
                    profiles.resetTiles();
                    saveProfiles();
                    applyProfile(lastLink);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void showProfiles() {
        final int n = profiles.list.size();
        String[] items = new String[n + 3];
        for (int i = 0; i < n; i++) items[i] = (i == profiles.current ? "●  " : "     ") + profiles.list.get(i).name;
        items[n] = "＋ Новый профиль (копия текущего)";
        items[n + 1] = "Переименовать текущий";
        items[n + 2] = "Удалить текущий";
        new AlertDialog.Builder(this)
                .setTitle("Профили экрана")
                .setItems(items, (d, which) -> {
                    if (which < n) {
                        profiles.current = which;
                        saveProfiles();
                        applyProfile(lastLink);
                    } else if (which == n) {
                        askName("Новый профиль", "", name -> {
                            profiles.add(name);
                            saveProfiles();
                            applyProfile(lastLink);
                        });
                    } else if (which == n + 1) {
                        askName("Название профиля", profiles.cur().name, name -> {
                            profiles.cur().name = name;
                            saveProfiles();
                            applyProfile(lastLink);
                        });
                    } else if (!profiles.removeCurrent()) {
                        toast("Последний профиль удалить нельзя");
                    } else {
                        saveProfiles();
                        applyProfile(lastLink);
                    }
                })
                .show();
    }

    private interface NameResult {
        void done(String name);
    }

    private void askName(String title, String initial, final NameResult result) {
        final EditText input = new EditText(this);
        input.setText(initial);
        input.setSingleLine(true);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        box.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("Сохранить", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) toast("Название не может быть пустым");
                    else result.done(name);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ---------- предупреждение о неисправностях ----------

    /** Включает/выключает цветовые зоны (синий/зелёный/жёлтый/красный) на приборах температур и наддува. */
    /** Внешняя "подсветка вокруг прибора" (ореол за ободком) — отдельно от цвета подсветки и дизайна панели. */
    private void toggleOuterGlow() {
        NeedleGauge.outerGlow = !NeedleGauge.outerGlow;
        prefs.edit().putBoolean("outer_glow", NeedleGauge.outerGlow).apply();
        for (NeedleGauge g : dial) g.invalidate();
        toast(NeedleGauge.outerGlow ? "Подсветка вокруг прибора включена" : "Подсветка вокруг прибора выключена");
    }

    private void toggleZoneColoring() {
        zoneColoring = !zoneColoring;
        prefs.edit().putBoolean("zone_colors", zoneColoring).apply();
        for (int i = 0; i < dial.length; i++) {
            dial[i].setZoneMode(zoneColoring, Params.get(dialId[i]).cold);
        }
        toast(zoneColoring ? "Цветовые зоны включены" : "Цветовые зоны выключены");
    }

    /** Применяет текущие настройки шлейфа прогрева ко всем трём крупным приборам. */
    private void applyTrail() {
        for (int i = 0; i < dial.length; i++) {
            Params.P q = Params.get(dialId[i]);
            dial[i].configureWarm(trail.enabled(q.id), trail.cold(q), trail.ready(q), trail.style(),
                    trail.coldColor(), trail.midColor(), trail.readyColor(), trail.intensity());
        }
    }

    /** Галочки: для каких приборов включён шлейф прогрева (работает только на трёх крупных приборах). */
    private void showTrailPicker() {
        final List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Params.P q : Params.ALL) {
            ids.add(q.id);
            names.add(q.unit.isEmpty() ? q.name : q.name + ", " + q.unit);
        }
        final boolean[] checked = new boolean[ids.size()];
        for (int i = 0; i < checked.length; i++) checked[i] = trail.enabled(ids.get(i));
        new AlertDialog.Builder(this)
                .setTitle("Шлейф прогрева: включить для...")
                .setMessage("Виден только на трёх крупных приборах, если на них выведен выбранный параметр")
                .setMultiChoiceItems(names.toArray(new String[0]), checked, (d, which, on) -> checked[which] = on)
                .setPositiveButton("Готово", (d, w) -> {
                    for (int i = 0; i < checked.length; i++) trail.setEnabled(ids.get(i), checked[i]);
                    applyTrail();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    /** Форма шлейфа, цвета по стадиям прогрева и интенсивность подсветки. */
    /**
     * Форма/цвета/интенсивность шлейфа прогрева. Раньше выбор цвета сохранялся только в локальный
     * массив и применялся лишь по кнопке «Готово» главного диалога — а кнопка цвета при этом не
     * показывала, что вообще выбрано, поэтому выглядело так, будто выбор ни на что не влияет.
     * Теперь всё применяется СРАЗУ (видно на приборах) и подпись кнопки сразу показывает выбранный
     * цвет; «Отмена» возвращает исходные значения, которые были до открытия диалога.
     */
    private void showTrailStyle() {
        // запоминаем исходное состояние — чтобы «Отмена» действительно отменяла
        final int origStyle = trail.style();
        final int[] origColors = {trail.coldColor(), trail.midColor(), trail.readyColor()};
        final float origIntensity = trail.intensity();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(22);
        box.setPadding(pad, dp(8), pad, 0);

        TextView shapeLabel = new TextView(this);
        shapeLabel.setText("Форма шлейфа");
        shapeLabel.setTextColor(MUTED);
        box.addView(shapeLabel);
        final android.widget.RadioGroup shapeGroup = new android.widget.RadioGroup(this);
        shapeGroup.setOrientation(LinearLayout.VERTICAL);
        String[] shapeNames = {"Рваный, воздушный (A)", "Облако (B)", "Ступеньками (C)"};
        for (int i = 0; i < shapeNames.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setText(shapeNames[i]);
            rb.setId(i + 1);
            rb.setTextColor(0xFFE6F0FF);
            shapeGroup.addView(rb);
        }
        shapeGroup.check(trail.style() + 1);
        shapeGroup.setOnCheckedChangeListener((g, checkedId) -> {
            trail.setStyle(Math.max(0, checkedId - 1));
            applyTrail();
        });
        box.addView(shapeGroup);

        final String[] colorNames = {"Красный", "Янтарный", "Голубой", "Зелёный", "Белый", "Синий", "Бирюзовый"};
        final int[] colorValues = {0xFFFF2D2D, 0xFFFF9A1F, 0xFF2DB4FF, 0xFF39E27D, 0xFFE6F0FF, 0xFF2D4FFF, 0xFF2DE0C7};
        final int[] chosen = {trail.coldColor(), trail.midColor(), trail.readyColor()};
        String[] stageNames = {"Цвет «холодно»", "Цвет «прогрев»", "Цвет «готово»"};
        Button[] stageBtn = new Button[3];
        for (int s = 0; s < 3; s++) {
            final int stage = s;
            Button b = flatButton(stageLabel(stageNames[stage], colorNames, colorValues, chosen[stage]));
            stageBtn[s] = b;
            b.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle(stageNames[stage])
                    .setItems(colorNames, (d, which) -> {
                        chosen[stage] = colorValues[which];
                        b.setText(stageLabel(stageNames[stage], colorNames, colorValues, chosen[stage]));
                        trail.setColors(chosen[0], chosen[1], chosen[2]);
                        applyTrail();
                    })
                    .show());
            box.addView(b, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        TextView intLabel = new TextView(this);
        intLabel.setText("Интенсивность подсветки");
        intLabel.setTextColor(MUTED);
        intLabel.setPadding(0, dp(10), 0, 0);
        box.addView(intLabel);
        final android.widget.SeekBar seek = new android.widget.SeekBar(this);
        seek.setMax(80);
        seek.setProgress((int) (trail.intensity() * 80));
        seek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar sb, int progress, boolean fromUser) {
                trail.setIntensity(Math.max(0.2f, progress / 80f));
                applyTrail();
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar sb) {
            }
        });
        box.addView(seek);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);

        new AlertDialog.Builder(this)
                .setTitle("Шлейф прогрева: вид и цвета (изменения видно сразу на приборах)")
                .setView(scroll)
                .setPositiveButton("Готово", null)
                .setNegativeButton("Отмена", (d, w) -> {
                    // всё уже применялось вживую — при отмене возвращаем как было
                    trail.setStyle(origStyle);
                    trail.setColors(origColors[0], origColors[1], origColors[2]);
                    trail.setIntensity(origIntensity);
                    applyTrail();
                })
                .show();
    }

    private String stageLabel(String title, String[] names, int[] values, int color) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == color) return title + ": " + names[i];
        }
        return title;
    }

    private void toggleAutoDtc() {
        boolean on = !prefs.getBoolean("dtc_auto", false);
        prefs.edit().putBoolean("dtc_auto", on).apply();
        if (session != null) session.setAutoDtc(on);
        toast(on ? "Слежение за ошибками включено: коды проверяются понемногу между обычными запросами"
                : "Слежение выключено: коды читаются при подключении и по кнопке «Ошибки»");
    }

    @Override
    public void onFaults(final List<String> codes) {
        final ObdSession s = (ObdSession) Thread.currentThread();
        runOnUiThread(() -> {
            if (!isCurrent(s)) return;
            boolean fresh = false;
            for (String c : codes) if (!faults.contains(c)) fresh = true;
            faults = new ArrayList<>(codes);
            if (codes.isEmpty()) {
                faultBanner.setVisibility(View.GONE);
                return;
            }
            String first = codes.get(0);
            faultBanner.setText("⚠ НЕИСПРАВНОСТЬ: " + first
                    + (codes.size() > 1 ? "   · и ещё " + (codes.size() - 1) + " — нажмите, чтобы прочитать" : ""));
            faultBanner.setVisibility(View.VISIBLE);
            if (fresh) {
                LOG.add("НЕИСПРАВНОСТИ: " + codes);
                blinkUntil = System.currentTimeMillis() + 20000;
                handler.removeCallbacks(blinker);
                handler.post(blinker);
                beep();
            }
        });
    }

    private Tile makeTile(String title, String unit, int decimals) {
        Tile t = new Tile();
        t.decimals = decimals;
        t.box = new LinearLayout(this);
        t.box.setOrientation(LinearLayout.VERTICAL);
        t.box.setGravity(Gravity.CENTER);
        t.box.setBackground(tileBackground());
        t.box.setPadding(dp(6), dp(2), dp(6), dp(4));

        TextView name = new TextView(this);
        name.setText(title);
        name.setAllCaps(true);
        name.setLetterSpacing(0.06f);
        name.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        name.setTextColor(0xFF93A0AC);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(1);
        t.box.addView(name);

        // значение и единицы на одной строке, по общей базовой линии
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_HORIZONTAL);
        t.value = new TextView(this);
        t.value.setText("– –");
        t.value.setTextColor(0xFFFFFFFF);
        t.value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        t.value.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        t.value.setMaxLines(1);
        t.value.setIncludeFontPadding(false);
        // мягкое свечение цифр в цвет подсветки
        t.value.setShadowLayer(dp(9), 0, 0, (NeedleGauge.accent & 0x00FFFFFF) | 0xB0000000);
        row.addView(t.value);
        t.unit = new TextView(this);
        t.unit.setText(unit);
        t.unit.setTextColor(0xFF7C8894);
        t.unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.unit.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        t.unit.setPadding(dp(5), 0, 0, 0);
        t.unit.setMaxLines(1);
        row.addView(t.unit);
        t.box.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return t;
    }

    // ---------- жизненный цикл и сессия ----------

    @Override
    protected void onStart() {
        super.onStart();
        if (graphMode) handler.post(graphTick);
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
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(beeper);
        if (tone != null) tone.release();
        if (recording) stopRecording();
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(beeper);
        handler.removeCallbacks(graphTick);
        if (recording) stopRecording();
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
            status.setText("●  Нужно разрешение на Bluetooth — нажмите «Подключение»");
            return;
        }
        for (NeedleGauge g : dial) g.clear();
        faults.clear();
        faultBanner.setVisibility(View.GONE);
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
            status.setText("●  " + text);
            status.setTextColor(connected ? 0xFF7BD88F : MUTED);
            if (!connected) {
                for (NeedleGauge g : dial) {
                    g.clear();
                    g.setAlarm(false);
                }
                lastValues.clear();
                limits.clearActive();
                refreshAlarms(false);
                for (Tile t : tiles.values()) {
                    t.value.setText("– –");
                    t.alarm = false;
                    t.value.setTextColor(0xFFFFFFFF);
                    t.box.setBackground(tileBackground());
                }
            }
        });
    }

    @Override
    public void onConnected(final CarLink link) {
        final ObdSession s = (ObdSession) Thread.currentThread();
        runOnUiThread(() -> {
            if (!isCurrent(s)) return;
            applyProfile(link);
            bindGraphs();
            s.setAutoDtc(prefs.getBoolean("dtc_auto", false));
        });
    }

    @Override
    public void onValue(final int id, final double value, final String unitHint) {
        final ObdSession s = (ObdSession) Thread.currentThread();
        runOnUiThread(() -> {
            if (!isCurrent(s)) return;
            lastValues.put(id, value);
            boolean firstPoint = history.get(id) == null;
            history.add(id, System.currentTimeMillis(), value);
            if (firstPoint) bindGraphs();
            // расход «сейчас» меняет единицы на ходу, а передача — не величина: порогов у них нет
            if (id != Ids.FUEL_NOW && id != Ids.GEAR) {
                int change = limits.update(id, value);
                if (change != 0) refreshAlarms(change > 0 && limits.sound(id));
                else if (limits.isActive(id)) updateBanner();
            }
            show(id, value, unitHint);
        });
    }

    /** Выводит значение на прибор и/или плитку, где этот параметр сейчас показан. */
    private void show(int id, double value, String unitHint) {
        boolean alarm = limits.isActive(id);
        for (int i = 0; i < dial.length; i++) {
            if (dialId[i] != id) continue;
            dial[i].setValue((float) value);
            dial[i].setAlarm(alarm);
        }
        Tile t = tiles.get(id);
        if (t == null) return;
        t.value.setText(String.format(Locale.US, "%." + t.decimals + "f", value));
        if (unitHint != null) t.unit.setText(unitHint);
        if (t.alarm != alarm) {
            t.alarm = alarm;
            t.value.setTextColor(alarm ? 0xFFFF3B30 : 0xFFFFFFFF);
            t.box.setBackground(alarm ? alarmBackground() : tileBackground());
        }
    }

    // ---------- критические значения ----------

    /** Начало красной зоны прибора: порог водителя, а если его нет — значение по умолчанию. */
    private float zone(int id, float fallback) {
        if (limits == null) return fallback;
        float h = limits.hi(id);
        return Float.isNaN(h) ? fallback : h;
    }

    private Object[] meta(int id) {
        Params.P q = Params.get(id);
        return new Object[]{id, q.name, q.unit, q.dec};
    }

    private static String num(float v, int decimals) {
        return String.format(Locale.US, "%." + Math.max(decimals, v == Math.rint(v) ? 0 : 1) + "f", v);
    }

    private Drawable alarmBackground() {
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF5A1010, 0xFF2A0606});
        bg.setStroke(dp(2), 0xFFFF3B30);
        bg.setCornerRadius(dp(10));
        return bg;
    }

    private boolean soundWanted() {
        if (muted) return false;
        for (Integer id : lastValues.keySet()) if (limits.isActive(id) && limits.sound(id)) return true;
        return false;
    }

    private void beep() {
        try {
            if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 100);
            tone.startTone(ToneGenerator.TONE_CDMA_ABBR_ALERT, 700);
        } catch (Exception ignored) {
            // на некоторых магнитолах генератор тонов недоступен — остаётся предупреждение на экране
        }
    }

    private void updateBanner() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, Double> e : lastValues.entrySet()) {
            int id = e.getKey();
            if (!limits.isActive(id)) continue;
            Object[] m = meta(id);
            float hi = limits.hi(id), lo = limits.lo(id);
            double v = e.getValue();
            boolean over = !Float.isNaN(hi) && v >= hi;
            if (sb.length() > 0) sb.append("      ");
            sb.append("⚠ ").append(((String) m[1]).toUpperCase()).append(": ")
                    .append(String.format(Locale.US, "%." + m[3] + "f", v)).append(' ').append(m[2])
                    .append(over ? "  (выше " + num(hi, 0) : "  (ниже " + num(lo, 0)).append(')');
        }
        if (sb.length() == 0) {
            banner.setVisibility(View.GONE);
        } else {
            banner.setText(sb.toString());
            banner.setVisibility(View.VISIBLE);
        }
    }

    /** Пересобирает полосу предупреждения и звук; beepNow — только что сработал порог со звуком. */
    private void refreshAlarms(boolean beepNow) {
        updateBanner();
        if (!limits.anyActive()) {
            muted = false;
            handler.removeCallbacks(beeper);
            return;
        }
        if (beepNow && !muted) {
            handler.removeCallbacks(beeper);
            beep();
            handler.postDelayed(beeper, 6000);
        }
    }

    /** После изменения порогов: красные зоны приборов и состояние тревог пересчитываются. */
    private void limitsChanged() {
        for (int i = 0; i < dial.length; i++) {
            dial[i].setWarn(zoneOf(Params.get(dialId[i])));
            dial[i].setAlarm(false);
        }
        bindGraphs();
        for (Tile t : tiles.values()) {
            t.alarm = false;
            t.value.setTextColor(0xFFFFFFFF);
            t.box.setBackground(tileBackground());
        }
        refreshAlarms(false);
    }

    private void editLimit(final int id) {
        if (id == Ids.FUEL_NOW || id == Ids.GEAR) {
            toast("Для этого параметра критическое значение не задаётся");
            return;
        }
        final Object[] m = meta(id);
        final int dec = (Integer) m[3];
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        TextView hint = new TextView(this);
        hint.setText("Когда показание дойдёт до границы, прибор покраснеет, сверху появится предупреждение "
                + "и прозвучит сигнал. Пустое поле — граница выключена."
                + (m[2].toString().isEmpty() ? "" : "\nЕдиницы: " + m[2]));
        box.addView(hint);
        final EditText hi = new EditText(this);
        hi.setHint("Предупреждать, если ВЫШЕ");
        hi.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        float h0 = limits.hi(id), l0 = limits.lo(id);
        if (!Float.isNaN(h0)) hi.setText(num(h0, 0));
        box.addView(hi);
        final EditText lo = new EditText(this);
        lo.setHint("Предупреждать, если НИЖЕ");
        lo.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        if (!Float.isNaN(l0)) lo.setText(num(l0, 0));
        box.addView(lo);
        final CheckBox snd = new CheckBox(this);
        snd.setText("Звуковой сигнал");
        snd.setChecked(limits.sound(id));
        box.addView(snd);
        new AlertDialog.Builder(this)
                .setTitle("Критическое значение: " + m[1])
                .setView(box)
                .setPositiveButton("Сохранить", (d, w) -> {
                    float h = parse(hi.getText().toString()), l = parse(lo.getText().toString());
                    if (!Float.isNaN(h) && !Float.isNaN(l) && l >= h) {
                        toast("Нижняя граница должна быть меньше верхней — не сохранено");
                        return;
                    }
                    limits.set(id, h, l, snd.isChecked());
                    limitsChanged();
                })
                .setNeutralButton("По умолчанию", (d, w) -> {
                    limits.reset(id);
                    limitsChanged();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private static float parse(String s) {
        s = s.trim().replace(',', '.');
        if (s.isEmpty()) return Float.NaN;
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return Float.NaN;
        }
    }

    /** Список всех параметров этой машины с их границами. */
    private void showLimitsList() {
        final List<Integer> ids = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        for (Params.P q : Params.ALL) {
            Object[] m = meta(q.id);
            int id = q.id;
            if (id == Ids.FUEL_NOW || id == Ids.GEAR) continue;
            if (lastLink != null && !lastLink.has(id)) continue;
            float h = limits.hi(id), l = limits.lo(id);
            String state;
            if (Float.isNaN(h) && Float.isNaN(l)) state = "не задано";
            else state = (Float.isNaN(l) ? "" : "ниже " + num(l, 0) + "  ") + (Float.isNaN(h) ? "" : "выше " + num(h, 0))
                    + (m[2].toString().isEmpty() ? "" : " " + m[2]) + (limits.sound(id) ? "  · звук" : "");
            ids.add(id);
            rows.add(m[1] + "\n" + state.trim());
        }
        new AlertDialog.Builder(this)
                .setTitle("Критические значения")
                .setItems(rows.toArray(new String[0]), (d, which) -> editLimit(ids.get(which)))
                .setNegativeButton("Закрыть", null)
                .show();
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
            AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Диагностика — ошибки двигателя");
            if (codes.isEmpty()) {
                b.setMessage("Ошибок нет.");
            } else {
                b.setView(dtcListView(codes));
            }
            // отдельная независимая кнопка сброса теперь в меню «Ещё» (resetEcuStandalone) —
            // работает в любой момент, не только после чтения кодов
            b.setNeutralButton("Сбросить ЭБУ", (d, w) -> resetEcuStandalone());
            b.setPositiveButton("Закрыть", null).show();
        });
    }

    /** Список кодов ошибок красным жирным текстом, каждый отдельной строкой. */
    private View dtcListView(List<String> codes) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int padH = dp(22), padV = dp(6);
        box.setPadding(padH, padV, padH, padV);
        for (String c : codes) {
            TextView t = new TextView(this);
            t.setText(c);
            t.setTextColor(0xFFFF5A5A);
            t.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            t.setPadding(0, dp(6), 0, dp(6));
            box.addView(t);
        }
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);
        return scroll;
    }

    // ---------- папка для логов (например, флешка) ----------

    private static final int REQ_LOG_FOLDER = 501;

    /** Открывает системный выбор папки — выбранная флешка/папка запоминается насовсем. */
    private void pickLogFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        try {
            startActivityForResult(i, REQ_LOG_FOLDER);
        } catch (Exception e) {
            toast("Эта магнитола не поддерживает выбор папки — сохраняйте через «Отправить»");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOG_FOLDER && resultCode == RESULT_OK && data != null) {
            Uri tree = data.getData();
            if (tree == null) return;
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            prefs.edit().putString("log_tree_uri", tree.toString()).apply();
            toast("Папка выбрана — журналы и записи параметров будут сохраняться туда же");
        }
    }

    /**
     * Если в «Ещё» выбрана папка для логов (например, флешка, вставленная в магнитолу) — кладёт
     * туда копию файла. Возвращает краткое описание места или null, если папка не выбрана
     * или сохранить не удалось (флешку вынули, права сброшены и т.п.) — тогда просто молча
     * остаётся обычное сохранение в «Загрузки».
     */
    private String writeToLogFolder(String name, String mime, byte[] bytes) {
        String treeStr = prefs.getString("log_tree_uri", null);
        if (treeStr == null) return null;
        try {
            Uri tree = Uri.parse(treeStr);
            Uri dir = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,
                    android.provider.DocumentsContract.getTreeDocumentId(tree));
            Uri doc = android.provider.DocumentsContract.createDocument(getContentResolver(), dir, mime, name);
            if (doc == null) return null;
            try (OutputStream os = getContentResolver().openOutputStream(doc)) {
                if (os == null) return null;
                os.write(bytes);
            }
            return "выбранная папка, файл " + name;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- журнал и «О программе» ----------

    private byte[] textBytesOrEmpty(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Пишет текущий журнал обмена в «Загрузки»/папку приложения и, если выбрана, на флешку. Без диалога. */
    private String[] writeTraceLogNow(String extraHeader) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "obd-panel-" + stamp + ".txt";
        final String text = "OBD Панель 1.25, " + Build.MANUFACTURER + " " + Build.MODEL + ", Android "
                + Build.VERSION.RELEASE + ", режим " + prefs.getString("mode", "-")
                + (extraHeader != null ? "\n" + extraHeader : "") + "\n" + LOG.dump();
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
        String usb = writeToLogFolder(name, "text/plain", textBytesOrEmpty(text));
        return new String[]{where, usb, text};
    }

    private void saveLog() {
        String[] r = writeTraceLogNow(null);
        final String where = r[0], usb = r[1], text = r[2];
        new AlertDialog.Builder(this)
                .setTitle("Журнал обмена")
                .setMessage((where != null ? "Сохранён: " + where : "Сохранить файл не удалось, но журнал можно отправить.")
                        + (usb != null ? "\nКопия: " + usb : ""))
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

    /**
     * Сохраняет в файл всё, что накопилось в кольцевом буфере за последние RECORD_WINDOW_MS:
     * показания по всем параметрам, которые хоть раз пришли, в формате CSV
     * (время_мс, параметр, единицы, значение), для разбора заезда на компьютере.
     * Буфер пишется постоянно, пока приложение открыто, — жать «Запись» заранее не нужно,
     * достаточно сохранить его сразу после интересного момента.
     */
    private static final long RECORD_WINDOW_MS = 10 * 60 * 1000;

    private void saveRecording() {
        long since = System.currentTimeMillis() - RECORD_WINDOW_MS;
        StringBuilder sb = new StringBuilder("time_ms,time,param,unit,value\n");
        SimpleDateFormat ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
        int rows = 0;
        for (Params.P q : Params.ALL) {
            History.Series s = history.get(q.id);
            if (s == null) continue;
            int from = s.firstSince(since);
            for (int i = from; i < s.size(); i++) {
                sb.append(s.time(i)).append(',').append(ts.format(new Date(s.time(i)))).append(',')
                        .append(q.name).append(',').append(q.unit).append(',')
                        .append(String.format(Locale.US, "%." + q.dec + "f", s.value(i))).append('\n');
                rows++;
            }
        }
        if (rows == 0) {
            toast("Пока нечего сохранять — нет данных от машины");
            return;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "obd-panel-rec-" + stamp + ".csv";
        String where = null;
        try {
            byte[] bytes = sb.toString().getBytes("UTF-8");
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv");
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
        final String finalWhere = where;
        final String usb = writeToLogFolder(name, "text/csv", textBytesOrEmpty(sb.toString()));
        new AlertDialog.Builder(this)
                .setTitle("Запись параметров")
                .setMessage((finalWhere != null ? "Сохранено: " + finalWhere : "Сохранить файл не удалось, но можно отправить.")
                        + (usb != null ? "\nКопия: " + usb : "")
                        + "\n\nПоследние " + (RECORD_WINDOW_MS / 60000) + " мин, " + rows + " точек.")
                .setPositiveButton("Отправить", (d, w) -> {
                    // через Intent проходит не больше ~1 МБ, берём последние строки
                    String csv = sb.toString();
                    String tail = csv.length() > 150000 ? csv.substring(csv.length() - 150000) : csv;
                    Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "Запись параметров OBD Панели")
                            .putExtra(Intent.EXTRA_TEXT, tail);
                    try {
                        startActivity(Intent.createChooser(send, "Отправить запись"));
                    } catch (Exception e) {
                        toast("Нет приложения для отправки");
                    }
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    // ---------- запись экрана приборов в видеофайл (кнопка REC) ----------

    /**
     * Начинает запись: кодирует именно то, что сейчас нарисовано на экране приборов ({@link #root}),
     * кадр за кадром (4 кадра в секунду — этого достаточно, чтобы потом понять, что показывали
     * приборы, а файл при этом остаётся небольшим). MediaCodec + MediaMuxer, без сторонних
     * библиотек и без androidx; пишется в приватную папку приложения, без запроса разрешений
     * на запись во внешнее хранилище.
     */
    private void startRecording() {
        if (recording) return;
        int w = root.getWidth(), h = root.getHeight();
        if (w <= 0 || h <= 0) {
            toast("Подождите, экран ещё не готов");
            return;
        }
        recW = Math.max(2, (w / 2) * 2);
        recH = Math.max(2, (h / 2) * 2);
        try {
            MediaFormat format = MediaFormat.createVideoFormat("video/avc", recW, recH);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 500_000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 4);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            recEncoder = MediaCodec.createEncoderByType("video/avc");
            recEncoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            recSurface = recEncoder.createInputSurface();
            recEncoder.start();

            File dir = new File(getExternalFilesDir(null), "rec");
            if (!dir.exists()) dir.mkdirs();
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            recOutPath = new File(dir, "obd-" + stamp + ".mp4").getAbsolutePath();
            recMuxer = new MediaMuxer(recOutPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            recMuxerStarted = false;
            recTrackIndex = -1;
            recording = true;
            recStartedAt = System.currentTimeMillis();
            recBtn.setText("⏺ СТОП");
            toast("Запись начата");
            handler.post(recFrameTick);
        } catch (Exception e) {
            toast("Не удалось начать запись: " + e.getMessage());
            releaseRecorder();
        }
    }

    private void captureRecordingFrame() {
        if (recSurface == null) return;
        android.graphics.Canvas canvas = null;
        try {
            canvas = recSurface.lockCanvas(null);
            canvas.drawColor(0xFF05080B);
            float sx = recW / (float) Math.max(1, root.getWidth());
            float sy = recH / (float) Math.max(1, root.getHeight());
            canvas.save();
            canvas.scale(sx, sy);
            root.draw(canvas);
            canvas.restore();
        } catch (Exception e) {
            stopRecording();
            return;
        } finally {
            if (canvas != null) {
                try {
                    recSurface.unlockCanvasAndPost(canvas);
                } catch (Exception ignored) {
                }
            }
        }
        drainEncoder(false);
    }

    private void drainEncoder(boolean endOfStream) {
        if (recEncoder == null) return;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int status = recEncoder.dequeueOutputBuffer(info, endOfStream ? 10000 : 0);
            if (status == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break;
                continue; // ждём до флага конца потока
            } else if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (recMuxerStarted) continue;
                recTrackIndex = recMuxer.addTrack(recEncoder.getOutputFormat());
                recMuxer.start();
                recMuxerStarted = true;
            } else if (status >= 0) {
                ByteBuffer buf = recEncoder.getOutputBuffer(status);
                if (buf == null) {
                    recEncoder.releaseOutputBuffer(status, false);
                    continue;
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (info.size != 0 && recMuxerStarted) {
                    buf.position(info.offset);
                    buf.limit(info.offset + info.size);
                    recMuxer.writeSampleData(recTrackIndex, buf, info);
                }
                recEncoder.releaseOutputBuffer(status, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
        }
    }

    private void stopRecording() {
        if (!recording) return;
        recording = false;
        handler.removeCallbacks(recFrameTick);
        try {
            if (recEncoder != null) {
                recEncoder.signalEndOfInputStream();
                drainEncoder(true);
            }
        } catch (Exception ignored) {
        }
        String path = recOutPath;
        long sec = (System.currentTimeMillis() - recStartedAt) / 1000;
        releaseRecorder();
        recBtn.setText("REC");
        // копия на флешку, как и для логов/CSV — тем же механизмом, если папка для логов выбрана
        String usb = null;
        if (path != null) {
            try {
                File f = new File(path);
                byte[] bytes = new byte[(int) f.length()];
                try (java.io.FileInputStream is = new java.io.FileInputStream(f)) {
                    int off = 0, n;
                    while (off < bytes.length && (n = is.read(bytes, off, bytes.length - off)) >= 0) off += n;
                }
                usb = writeToLogFolder(f.getName(), "video/mp4", bytes);
            } catch (Exception ignored) {
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("Запись сохранена")
                .setMessage("Длительность: " + sec + " с" + (usb != null ? " — копия сохранена и на флешку" : ""))
                .setPositiveButton("Смотреть", (d, w) -> showRecordingsArchive())
                .setNegativeButton("Позже", null)
                .show();
    }

    private void releaseRecorder() {
        try {
            if (recMuxer != null) {
                if (recMuxerStarted) recMuxer.stop();
                recMuxer.release();
            }
        } catch (Exception ignored) {
        }
        try {
            if (recEncoder != null) {
                recEncoder.stop();
                recEncoder.release();
            }
        } catch (Exception ignored) {
        }
        try {
            if (recSurface != null) recSurface.release();
        } catch (Exception ignored) {
        }
        recMuxer = null;
        recEncoder = null;
        recSurface = null;
        recMuxerStarted = false;
        recTrackIndex = -1;
    }

    /** Список сохранённых записей — выбрал файл, сразу открылось видео прямо в программе. */
    private void showRecordingsArchive() {
        File dir = new File(getExternalFilesDir(null), "rec");
        File[] files = dir.exists() ? dir.listFiles((d, name) -> name.endsWith(".mp4")) : null;
        if (files == null || files.length == 0) {
            toast("Записей пока нет — нажмите REC на экране приборов");
            return;
        }
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        final String[] names = new String[files.length];
        SimpleDateFormat fmt = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US);
        for (int i = 0; i < files.length; i++) {
            names[i] = fmt.format(new Date(files[i].lastModified())) + "   ·   " + (files[i].length() / 1024) + " КБ";
        }
        final File[] finalFiles = files;
        new AlertDialog.Builder(this)
                .setTitle("Архив записей")
                .setItems(names, (d, which) -> playRecording(finalFiles[which]))
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private void playRecording(File f) {
        android.widget.VideoView vv = new android.widget.VideoView(this);
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        frame.addView(vv, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, dp(380)));
        android.widget.MediaController mc = new android.widget.MediaController(this);
        vv.setVideoPath(f.getAbsolutePath());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(f.getName())
                .setView(frame)
                .setNegativeButton("Закрыть", null)
                .create();
        mc.setAnchorView(vv);
        vv.setMediaController(mc);
        vv.setOnPreparedListener(mp -> vv.start());
        vv.setOnErrorListener((mp, what, extra) -> {
            toast("Не удалось воспроизвести файл");
            return true;
        });
        dialog.setOnDismissListener(d -> vv.stopPlayback());
        dialog.show();
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("OBD Панель 1.25")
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
        runOnUiThread(() -> toast(ok
                ? "Сброс выполнен — ЭБУ подтвердил"
                : "ЭБУ не подтвердил сброс — проверьте подключение (зажигание включено, двигатель заглушён) и попробуйте ещё раз"));
    }

    @Override
    public void onClearWarning(final String warning) {
        runOnUiThread(() -> new AlertDialog.Builder(this)
                .setTitle("Сбросить ЭБУ?")
                .setMessage(warning)
                .setPositiveButton("Сбросить", (d, w) -> {
                    if (session != null && session.isConnected()) session.requestClear();
                    else toast("Нет связи с ЭБУ");
                })
                .setNegativeButton("Отмена", null)
                .show());
    }

    /** Отдельная кнопка сброса ЭБУ — работает независимо от диагностики, даже если ошибок не было прочитано. */
    private void resetEcuStandalone() {
        if (session == null || !session.isConnected()) {
            toast("Нет связи с ЭБУ — подключитесь, затем повторите");
            return;
        }
        session.requestClearWarning();
    }

    /** Поиск других блоков (АБС и т.п.) на шине — только для SSM (Subaru), только чтение. */
    private void probeOtherUnits() {
        if (session == null || !session.isConnected()) {
            toast("Нет связи с машиной — подключитесь, затем повторите");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Поиск блоков на шине")
                .setMessage("Переберём адреса на K-line и посмотрим, какие блоки (кроме уже известных ЭБУ "
                        + "двигателя и АКПП) отвечают — например, АБС. Только чтение, ничего не меняем и "
                        + "не пишем в блоки. Это долго — 2-3 минуты, приборы на это время замрут. Начать?")
                .setPositiveButton("Начать", (d, w) -> {
                    toast("Поиск блоков начат, подождите 2-3 минуты…");
                    session.requestProbeUnits();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    @Override
    public void onProbe(final List<String> found, final String error) {
        runOnUiThread(() -> {
            if (found == null) {
                toast(error != null
                        ? "Не удалось завершить поиск: " + error
                        : "Этот протокол (ELM327/OBD-II) не поддерживает поиск блоков по адресам SSM");
                return;
            }
            // журнал с результатами поиска сохраняется сразу сам — не нужно отдельно нажимать «Сохранить»
            StringBuilder header = new StringBuilder("Поиск блоков на шине — найдено адресов: ").append(found.size());
            for (String s : found) header.append("\n").append(s);
            String[] r = writeTraceLogNow(header.toString());
            String where = r[0], usb = r[1];
            String saved = (where != null ? "Журнал сохранён: " + where : "Сохранить файл не удалось")
                    + (usb != null ? "\nИ на флешку: " + usb : "\nНа флешку НЕ сохранено — папка для логов не выбрана (см. «Ещё → Папка для логов»)");

            if (found.isEmpty()) {
                new AlertDialog.Builder(this)
                        .setTitle("Поиск блоков")
                        .setMessage("Кроме уже известных ЭБУ двигателя и (если есть) АКПП, на K-line по SSM "
                                + "никто больше не ответил. Это может означать, что блок АБС на этой машине "
                                + "подключён к другой шине (например, CAN) — для него потребуется другой "
                                + "адаптер/доступ, K-line SSM тут не поможет.\n\n" + saved)
                        .setPositiveButton("Понятно", null)
                        .show();
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (String s : found) sb.append(s).append("\n\n");
            sb.append(saved);
            new AlertDialog.Builder(this)
                    .setTitle("Поиск блоков — найдено: " + found.size())
                    .setMessage(sb.toString().trim())
                    .setPositiveButton("Понятно", null)
                    .show();
        });
    }

    /**
     * Прослушивание CAN-шины «вслепую» (без запросов, просто кто что передаёт сам) — чтобы вычислить ID
     * блока АБС и других блоков, для которых нет документированных адресов. Работает только через OpenPort2
     * (у ELM327/OBD-II нет доступа к сырым CAN-кадрам).
     */
    private void sniffCanBus() {
        if (session == null || !session.isConnected()) {
            toast("Нет связи с машиной — подключитесь, затем повторите");
            return;
        }
        if (sniffingCan) {
            toast("Прослушивание уже идёт — осталось немного, подождите");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Прослушать CAN-шину")
                .setMessage("Полторы минуты просто послушаем, что само едет по CAN-шине (500 кбит/с) — ничего не "
                        + "запрашиваем, только читаем. Нажмите «Начать», пока машина ещё стоит: после этого можно "
                        + "заводить двигатель, выезжать и по пути несколько раз нажать на тормоз и покрутить руль "
                        + "— это разбудит блок АБС и руля, и их ID станут видны в результате. Телефон трогать "
                        + "больше не нужно — результат сам сохранится в журнал, когда время выйдет. Приборы на "
                        + "это время замрут. Начать?")
                .setPositiveButton("Начать", (d, w) -> {
                    sniffingCan = true;
                    sniffEndAt = System.currentTimeMillis() + CAN_SNIFF_MS;
                    canSniffBtn.setEnabled(false);
                    handler.removeCallbacks(sniffTick);
                    handler.post(sniffTick);
                    session.requestSniffCan(CAN_SNIFF_MS);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    @Override
    public void onSniff(final List<String> found, final String error) {
        runOnUiThread(() -> {
            sniffingCan = false;
            handler.removeCallbacks(sniffTick);
            canSniffBtn.setEnabled(true);
            if (found == null) {
                toast(error != null
                        ? "Не удалось завершить прослушивание: " + error
                        : "Этот адаптер (ELM327/OBD-II) не поддерживает прослушивание CAN-шины");
                return;
            }
            StringBuilder header = new StringBuilder("Прослушивание CAN-шины — найдено ID: ").append(found.size());
            for (String s : found) header.append("\n").append(s);
            String[] r = writeTraceLogNow(header.toString());
            String where = r[0], usb = r[1];
            String saved = (where != null ? "Журнал сохранён: " + where : "Сохранить файл не удалось")
                    + (usb != null ? "\nИ на флешку: " + usb : "\nНа флешку НЕ сохранено — папка для логов не выбрана (см. «Ещё → Папка для логов»)");

            if (found.isEmpty()) {
                new AlertDialog.Builder(this)
                        .setTitle("Прослушивание CAN-шины")
                        .setMessage("Ни одного кадра не поймано — либо CAN на этом адаптере сейчас недоступен, "
                                + "либо зажигание было выключено. Включите зажигание и попробуйте снова.\n\n" + saved)
                        .setPositiveButton("Понятно", null)
                        .show();
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("Список отсортирован по числу кадров — то, что менялось, когда вы жали тормоз/рулили, "
                    + "скорее всего и есть АБС/руль. Полный список ID со временем поможет точнее — пришлите "
                    + "журнал, разберём вместе.\n\n");
            int shown = 0;
            for (String s : found) {
                if (shown >= 30) {
                    sb.append("…и ещё ").append(found.size() - shown).append(" ID — все есть в сохранённом журнале.\n\n");
                    break;
                }
                sb.append(s).append("\n\n");
                shown++;
            }
            sb.append(saved);
            new AlertDialog.Builder(this)
                    .setTitle("Прослушивание CAN — найдено ID: " + found.size())
                    .setMessage(sb.toString().trim())
                    .setPositiveButton("Понятно", null)
                    .show();
        });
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
