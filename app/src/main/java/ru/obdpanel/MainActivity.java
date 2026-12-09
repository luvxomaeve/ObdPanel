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
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.media.AudioManager;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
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
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.SeekBar;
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
import java.util.HashSet;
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
        /** Какой параметр показывает именно эта плитка. Один параметр может стоять на нескольких. */
        int id;
        LinearLayout box;
        TextView value, unit;
        /** Второе значение — только у составной плитки «Пик наддув» (обороты в момент пика). */
        TextView value2;
        int decimals;
        boolean alarm;
    }

    private SharedPreferences prefs;
    private TextView status;
    /** Три стрелочных прибора (слева, в центре, справа) и что на каждом сейчас показано. */
    private NeedleGauge[] dial = new NeedleGauge[3];
    private int[] dialId = {Ids.SPEED, Ids.RPM, Ids.BOOST};
    private Profiles profiles;
    private Button profileBtn;

    // предупреждение о неисправностях
    private TextView faultBanner;

    /**
     * Коды, которые человек уже посмотрел или сбросил. Полоса по ним больше не поднимается.
     * Хранится в настройках: после перезапуска программы старый код из памяти ЭБУ не должен
     * снова лезть на экран. Поднимется заново, только если ЭБУ сообщит о нём как о текущем
     * после признания — то есть неисправность действительно повторилась.
     */
    private final Set<String> faultsSeen = new HashSet<>();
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

    // ---------- фон экрана («табличка»): цвет, прозрачность, декоративный слой ----------
    private static final int PANEL_BG_DEFAULT = 0; // сигнальное значение — «как по умолчанию»
    private static final int LAYER_NONE = 0, LAYER_CARBON = 1, LAYER_BRUSHED = 2, LAYER_PERF = 3;
    private int panelBgColor;
    private int panelBgAlpha;
    private int panelBgLayer;
    private int panelThemeIndex;

    // ---------- сворачиваемая верхняя панель ----------
    private LinearLayout top;
    private TextView miniDot;
    private TextView collapseHandle;
    private TextView depthBtn;

    // ---------- переключатель стиля приборной панели (компактная панель, не диалог) ----------
    private HorizontalScrollView stylePanel;

    // ---------- два дополнительных параметра между приборами (отдельная строка фиксированной высоты) ----------
    private LinearLayout gapRow;
    private final LinearLayout[] gapCell = new LinearLayout[2];
    private final int[] gapIds = {Ids.AFR, Ids.COOLANT};
    private final Tile[] gapTile = new Tile[2];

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
    private Button recBtn, stopBtn;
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

    private interface Pick {
        void pick(int id);
    }
    private LinearLayout tilesBox;
    /**
     * Плитки в том же порядке, что и в профиле. Именно список, а не карта по параметру:
     * один и тот же параметр можно поставить на несколько мест, и тогда карта их склеивала,
     * а перетаскивание хватало не ту плитку.
     */
    private final List<Tile> tiles = new ArrayList<>();
    private ObdSession session;
    private boolean askedOnce;
    private CarLink lastLink;

    // критические значения
    private Limits limits;
    private TextView banner;
    private final Map<Integer, Double> lastValues = new HashMap<>();
    private boolean muted;

    /**
     * Тест стрелок делается один раз за запуск программы. Поле статическое: при возврате из фона
     * и при пересоздании Activity (поворот, смена темы) процесс живёт дальше, значит и тест
     * уже был — повторять его не нужно.
     */
    private static boolean selfTestDone;

    /** Ниже этого двигатель считается незаведённым: стартер, глушение, стоянка. */
    private static final double ENGINE_RUNNING_RPM = 300;

    /** Что уже погашено из-за незаведённого двигателя — чтобы не гасить одно и то же каждый опрос. */
    private final Set<Integer> blanked = new HashSet<>();

    /** Когда параметр последний раз приходил от ЭБУ — для проверки протокола. */
    private final Map<Integer, Long> lastSeenAt = new HashMap<>();

    /** Сколько раз параметр приходил за этот сеанс — видно, кого опрашивают редко, а кого часто. */
    private final Map<Integer, Integer> seenCount = new HashMap<>();

    /**
     * Рабочий набор: то, что человек проверил на своей машине и хочет видеть в списках выбора.
     * Программа идёт на разные Subaru, и набор у каждой свой — поэтому он хранится в настройках,
     * а не зашит в код. По умолчанию — дежурный список.
     */
    private final Set<Integer> workParams = new HashSet<>();

    /** Предыдущее состояние двигателя: по переходу сам пишем срез параметров в журнал. */
    private Boolean engineWasRunning;

    /**
     * Дежурные параметры — то, что смотрят за рулём. Остальное лежит во вкладке «Все».
     */
    private static final int[] DUTY_PARAMS = {
            Ids.RPM, Ids.SPEED, Ids.BOOST, Ids.MAP, Ids.AFR, Ids.COOLANT, Ids.ATF, Ids.INTAKE,
            Ids.THROTTLE, Ids.LOAD, Ids.TIMING, Ids.KNOCK, Ids.FUEL_TRIM_SHORT, Ids.FUEL_TRIM_LONG,
            Ids.MAF, Ids.VOLTAGE,
    };

    /** Насколько поджаты циферблаты, когда верхняя панель кнопок открыта. */
    private static final float DIAL_SCALE_COMPACT = 0.90f;

    /** На сколько dp строка из двух плиток поднята в пустоту под приборами. */
    private static final int GAP_RISE_COMPACT = 30;  // панель открыта, приборы поджаты
    private static final int GAP_RISE_WIDE = 12;     // панель свёрнута, приборы во всю ячейку

    /**
     * Тревога держится заданное время, даже если показание уже вернулось в норму. Иначе короткий
     * всплеск (наддув на разгоне — это около секунды) гасит полосу, пульсацию и звук почти сразу
     * после появления, и предупреждение невозможно заметить за рулём.
     */
    private static final long PULSE_HOLD_MS = 10000;
    private static final long BANNER_HOLD_MS = 5000;
    /** Когда сработал порог по параметру и какое значение при этом было (его и показываем). */
    private final Map<Integer, Long> alarmAt = new HashMap<>();

    /**
     * Параметры, по которым водитель уже всё понял и убрал предупреждение тапом. Полоса,
     * пульсация и звук по ним молчат до следующего срабатывания — то есть пока показание не
     * вернётся в норму и не выйдет за порог заново. Смысл в том, что одного понимания
     * достаточно: висящая полоса дальше только закрывает приборы.
     */
    private final Set<Integer> dismissed = new HashSet<>();
    private final Map<Integer, Double> alarmValue = new HashMap<>();

    // ---------- пик наддува (значение + обороты в момент пика) ----------
    private double peakBoostBar = Double.NaN;
    private double peakBoostRpm = Double.NaN;
    /** Свой генератор сигналов: ToneGenerator нужного «рваного» звука не умеет (см. Beeper). */
    private final Beeper horn = new Beeper();
    /** Сигнал звучит сейчас — по нему тап глушит, а пульсация знает, что ещё не всё отзвучало. */
    private long hornUntil;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /**
     * Звуковое предупреждение звучит не бесконечно, а около пяти секунд — столько, сколько
     * длится выбранный сигнал. Дальше остаётся только пульсация прибора, пока показание не
     * вернётся в норму. Тап по сработавшему прибору или плитке глушит звук сразу, пульсация
     * остаётся.
     */
    private int alarmSoundId = -1;


    /**
     * Раз в минуту отмечает в журнале действий, идут ли вообще данные от машины.
     * Сами показания не пишем — журнал должен оставаться читаемым, нужен только факт
     * «данные идут / данные встали», чтобы отличить сломанную настройку от обрыва связи.
     */
    private int valuesThisMinute;
    private final Runnable actPulse = new Runnable() {
        @Override
        public void run() {
            boolean conn = session != null && session.isConnected();
            ActLog.add("ДАННЫЕ за минуту: " + valuesThisMinute + " показаний, параметров "
                    + lastValues.size() + ", связь " + (conn ? "есть" : "нет")
                    + (graphMode ? ", режим графиков" : ""));
            valuesThisMinute = 0;
            mirrorActLog();
            handler.postDelayed(this, 60000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("obd", MODE_PRIVATE);

        // журнал действий включается сам, с первой секунды: по нему потом видно, что нажимали и что не сработало
        ActLog.init(this, BuildConfig.VERSION_NAME, title() + ", " + Build.MANUFACTURER + " "
                + Build.MODEL + ", Android " + Build.VERSION.RELEASE);
        ActLog.installCrashHandler();
        // Демо-режим, записанный в настройках прошлыми версиями, снимаем: теперь он разовый.
        if ("demo".equals(prefs.getString("mode", ""))) {
            prefs.edit().putString("mode", "usb").apply();
            ActLog.act("демо-режим снят из настроек — теперь он держится только до закрытия программы");
        }
        loadPickedDefs();
        logSettingsSnapshot("настройки при запуске");

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        // фон экрана («табличка») — цвет, прозрачность и декоративный слой настраиваются отдельно
        panelBgColor = prefs.getInt("panel_bg_color", PANEL_BG_DEFAULT);
        panelBgAlpha = prefs.getInt("panel_bg_alpha", 255);
        loadWorkParams();
        loadFaultsSeen();
        panelThemeIndex = prefs.getInt("panel_theme", 0);
        panelBgLayer = prefs.getInt("panel_bg_layer", PanelTheme.get(panelThemeIndex).layer);
        applyPanelBackground();
        NeedleGauge.accent = prefs.getInt("accent", 0xFFFF2D2D);
        NeedleGauge.theme = prefs.getInt("gauge_theme", NeedleGauge.THEME_CHROME);
        NeedleGauge.outerGlow = prefs.getBoolean("outer_glow", false);
        NeedleGauge.depth3d = prefs.getBoolean("depth_3d", false);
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
        profiles = Profiles.parse(prefs.getString("profiles", null));
        String gapSaved = prefs.getString("gap_ids", null);
        if (gapSaved != null) {
            try {
                String[] gp = gapSaved.split(",");
                for (int i = 0; i < gapIds.length && i < gp.length; i++) gapIds[i] = Integer.parseInt(gp[i].trim());
            } catch (NumberFormatException ignored) {
            }
        }
        int pad = dp(8);
        root.setPadding(pad, pad, pad, pad);

        // Верхняя строка: статус и кнопки-иконки (без подписей, чтобы экономить место)
        top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        // слева зарезервировано место под кнопку сворачивания: она лежит поверх панели и всегда
        // на одном месте, поэтому статус начинается правее её
        top.setPadding(dp(62), 0, 0, 0);
        status = new TextView(this);
        status.setTextColor(MUTED);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        status.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        status.setPadding(dp(6), dp(6), dp(6), dp(6));
        status.setMaxLines(2);
        status.setText("●  Адаптер не выбран");
        status.setOnClickListener(v -> onStatusTap());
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
        graphsBtn = iconButton("📈");
        graphsBtn.setContentDescription("Графики");
        graphsBtn.setOnClickListener(v -> setGraphMode(!graphMode));
        profileBtn = iconButton("👤");
        profileBtn.setContentDescription("Профиль");
        profileBtn.setOnClickListener(v -> showProfiles());
        top.addView(profileBtn);
        Button dtc = iconButton("🔧");
        dtc.setContentDescription("Диагностика");
        dtc.setOnClickListener(v -> onDtcClick());
        top.addView(dtc);
        Button conn = iconButton("🔌");
        conn.setContentDescription("Подключение");
        conn.setOnClickListener(v -> showConnectionDialog());
        top.addView(conn);
        Button styleBtn = iconButton("🎨");
        styleBtn.setContentDescription("Стиль приборной панели");
        styleBtn.setOnClickListener(v -> toggleStylePanel());
        top.addView(styleBtn);
        Button more = iconButton("⚙");
        more.setContentDescription("Настройки");
        more.setOnClickListener(this::showMoreMenu);
        top.addView(more);
        recBtn = iconButton("●");
        recBtn.setContentDescription("Запись");
        recBtn.setOnClickListener(v -> {
            if (!recording) startRecording();
        });
        top.addView(recBtn);
        stopBtn = iconButton("■");
        stopBtn.setContentDescription("Остановить запись");
        stopBtn.setVisibility(View.GONE);
        stopBtn.setOnClickListener(v -> {
            if (recording) stopRecording();
        });
        top.addView(stopBtn);
        Button archiveBtn = iconButton("📁");
        archiveBtn.setContentDescription("Архив");
        archiveBtn.setOnClickListener(v -> showRecordingsArchive());
        top.addView(archiveBtn);
        Button minBtn = iconButton("–");
        minBtn.setContentDescription("Свернуть");
        minBtn.setTextColor(0xFF4FA3FF);
        minBtn.setOnClickListener(v -> moveTaskToBack(true));
        top.addView(minBtn);
        Button closeBtn = iconButton("✕");
        closeBtn.setContentDescription("Закрыть");
        closeBtn.setTextColor(0xFFFF6B6B);
        ((GradientDrawable) closeBtn.getBackground()).setStroke(dp(1), 0xFFB33A3A);
        closeBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Закрыть программу?")
                .setMessage("Настройки и раскладка уже сохранены — при следующем запуске всё будет как сейчас.")
                .setPositiveButton("Закрыть", (d, w) -> finishAndRemoveTask())
                .setNegativeButton("Отмена", null)
                .show());
        top.addView(closeBtn);

        FrameLayout topWrap = new FrameLayout(this);
        topWrap.addView(top, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        miniDot = new TextView(this);
        miniDot.setText("●");
        miniDot.setTextColor(MUTED);
        miniDot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        miniDot.setPadding(dp(8), dp(6), dp(8), dp(6));
        miniDot.setVisibility(View.GONE);
        miniDot.setOnClickListener(v -> onStatusTap());
        FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        // точка статуса — сразу справа от кнопки сворачивания, чтобы они не наезжали друг на друга
        dotLp.setMargins(dp(62), 0, 0, 0);
        topWrap.addView(miniDot, dotLp);
        root.addView(topWrap, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Одна кнопка двойного назначения, всегда на одном месте — слева, у зелёного огонька:
        // нажал — панель свернулась, нажал ещё раз — развернулась. Она лежит НАД панелью
        // (в topWrap), поэтому не исчезает вместе с ней, когда панель свёрнута. Отдельной строки
        // под неё больше нет — то место забирают приборы.
        collapseHandle = smallHandle("▲");
        collapseHandle.setOnClickListener(v -> toggleToolbar());
        topWrap.addView(collapseHandle, new FrameLayout.LayoutParams(dp(54), dp(32),
                Gravity.TOP | Gravity.START));

        // компактная панель выбора стиля приборов — не диалог, приборы остаются видны выше неё,
        // при нажатии на образец стиль применяется сразу же
        stylePanel = buildStylePanel();
        stylePanel.setVisibility(View.GONE);
        root.addView(stylePanel, new LinearLayout.LayoutParams(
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
        // Тап по полосе убирает её целиком — вместе со звуком и пульсацией по всем параметрам,
        // которые сейчас в полосе. Это тот же жест «понял», но сразу по всему, что сработало.
        banner.setOnClickListener(v -> {
            muted = true;
            stopSignal();
            StringBuilder names = new StringBuilder();
            for (Integer id : new ArrayList<>(lastValues.keySet())) {
                if (!bannerActive(id) && !pulseActive(id)) continue;
                dismissed.add(id);
                if (names.length() > 0) names.append(", ");
                names.append(Params.get(id).name);
            }
            updateBanner();
            handler.removeCallbacks(alarmPulseTick);
            handler.post(alarmPulseTick);
            ActLog.tap("тап по полосе — убраны предупреждения: "
                    + (names.length() > 0 ? names : "нет активных"));
            toast("Понял — убрал. Напомню, если выйдет за порог снова");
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
            ActLog.tap("полоса неисправности — открыт список кодов: " + faults);
            blinkUntil = 0;
            faultBanner.setAlpha(1f);
            stopSignal();
            int cur = 0;
            for (String c : faults) if (isCurrentFault(c)) cur++;
            new AlertDialog.Builder(this)
                    .setTitle("Неисправности: сейчас " + cur + ", в памяти " + (faults.size() - cur))
                    .setView(dtcListView(faults))
                    .setNeutralButton("Диагностика", (d, w) -> onDtcClick())
                    // прочитал — полоса уходит; поднимется, только если код появится снова
                    .setPositiveButton("Скрыть полосу", (d, w) -> acknowledgeFaults("прочитано"))
                    .setNegativeButton("Оставить", null)
                    .show();
        });
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fl.setMargins(0, dp(4), 0, 0);
        root.addView(faultBanner, fl);

        // Основная часть: сверху стрелочные приборы (раскладка настраивается), затем тонкая
        // строка с двумя доп. параметрами в зазорах между приборами, снизу плитки.
        gaugesBox = new LinearLayout(this);
        gaugesBox.setOrientation(LinearLayout.VERTICAL);
        unclip(gaugesBox);
        root.addView(gaugesBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.9f));
        rebuildGauges();

        gapRow = buildGapRow();
        unclip(gapRow);
        unclip(root);
        // высота под название + крупное значение: при dp(30) значение обрезалось пополам.
        // отрицательный верхний отступ поднимает строку в пустоту под приборами, ближе к ним
        // высота ПО СОДЕРЖИМОМУ: при любой фиксированной высоте крупное значение обрезается
        // (так было и с 30 dp, и с 52 dp — на фото с магнитолы цифры срезало пополам)
        LinearLayout.LayoutParams gapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gapLp.setMargins(0, -dp(GAP_RISE_COMPACT), 0, 0);
        root.addView(gapRow, gapLp);

        tilesBox = new LinearLayout(this);
        tilesBox.setOrientation(LinearLayout.VERTICAL);
        unclip(tilesBox);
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

        moreRow(box, pw, () -> graphMode ? "Показать приборы" : "Показать графики", false, () -> setGraphMode(!graphMode));
        moreRow(box, pw, "Плитки на экране", false, this::showTilePicker);
        moreRow(box, pw, "Наши показания сейчас (живые счётчики)", false, this::showParamAudit);
        moreRow(box, pw, "Критические значения", false, this::showLimitsList);
        moreRow(box, pw, "Сбросить ЭБУ (коды/адаптации)", false, this::resetEcuStandalone);
        moreRow(box, pw, () -> prefs.getBoolean("dtc_auto", true)
                ? "Следить за ошибками: включено" : "Следить за ошибками: выключено", true, this::toggleAutoDtc);
        moreRow(box, pw, () -> "Скрытые коды: " + faultsSeen.size() + " — показывать снова", false,
                this::forgetSeenFaults);
        moreRow(box, pw, () -> "Тема панели: " + pt().name, false, this::pickPanelTheme);
        moreRow(box, pw, () -> "Сигналы: " + warnVoice().name + " / " + faultVoice().name,
                false, this::pickSignals);
        moreRow(box, pw, "Цвет подсветки и стрелки", false, this::pickAccent);
        moreRow(box, pw, "Фон панели (цвет, слой, прозрачность)", false, this::showPanelBgDialog);
        moreRow(box, pw, () -> NeedleGauge.outerGlow
                ? "Подсветка вокруг прибора: включена" : "Подсветка вокруг прибора: выключена", true, this::toggleOuterGlow);
        moreRow(box, pw, "Что отдаёт машина — все 245 параметров", false, this::startCarScan);
        moreRow(box, pw, "Журнал действий (для разбора)", false, this::showActLog);
        moreRow(box, pw, "Сохранить журнал обмена", false, this::saveLog);
        moreRow(box, pw, "Сохранить запись параметров", false, this::saveRecording);
        moreRow(box, pw, () -> prefs.getString("log_tree_uri", null) != null
                ? "Папка для логов: " + LOG_DIR_NAME + "/" + ActLog.fileName()
                : "Папка для логов (флешка): не выбрана", false, this::pickLogFolder);
        moreRow(box, pw, "Убрать с флешки журналы прошлых прошивок", false, this::cleanOldLogsOnStick);
        moreRow(box, pw, "Архив записей (REC)", false, this::showRecordingsArchive);
        moreRow(box, pw, "О программе", false, this::showAbout);

        pw.showAsDropDown(anchor);
    }

    /** Название с номером версии — берётся из сборки, поэтому его не надо править руками. */
    private static String title() {
        return "OBD Панель " + BuildConfig.VERSION_NAME;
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
            ActLog.tap("меню «⋮» → " + label.get());
            try {
                action.run();
            } catch (RuntimeException e) {
                ActLog.err("пункт меню «" + label.get() + "»", e);
                throw e;
            }
            if (keepOpen) {
                row.setText(label.get());
                ActLog.act("стало: " + label.get());
            } else {
                pw.dismiss();
            }
        });
        box.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        View div = new View(this);
        div.setBackgroundColor(0xFF262F38);
        box.addView(div, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
    }

    private void pickAccent() {
        // Цвет подсветки колец/цифр и стрелки — не зависит от стиля приборной панели (панель-палитра).
        final String[] names = {"Красный", "Янтарный", "Голубой", "Зелёный", "Белый",
                "Фиолетовый", "Бирюзовый", "Оранжевый", "Розовый"};
        final int[] colors = {0xFFFF2D2D, 0xFFFF9A1F, 0xFF2DB4FF, 0xFF39E27D, 0xFFE6F0FF,
                0xFFB06BFF, 0xFF2DE0C7, 0xFFFF7A1E, 0xFFFF5FA8};
        new AlertDialog.Builder(this)
                .setTitle("Цвет подсветки и стрелки")
                .setItems(names, (d, which) -> {
                    ActLog.tap("цвет подсветки «" + names[which] + "»");
                    ActLog.set("цвет подсветки", ActLog.color(NeedleGauge.accent), ActLog.color(colors[which]));
                    NeedleGauge.accent = colors[which];
                    prefs.edit().putInt("accent", colors[which]).apply();
                    for (NeedleGauge g : dial) g.invalidate();
                    refreshDepthToggle();
                    buildTiles(lastLink);
                    ActLog.act("применён цвет " + ActLog.color(NeedleGauge.accent)
                            + " при стиле " + themeName(NeedleGauge.theme));
                })
                .show();
    }

    /**
     * Пишет в журнал действий полный срез настроек. Нужен в двух местах: при запуске (видно, с чего
     * начинали) и после любого изменения оформления (видно, что настройка действительно применилась,
     * а не только нажалась).
     */
    private void logSettingsSnapshot(String why) {
        ActLog.add("--- " + why + " ---");
        ActLog.add("  подключение: режим " + (mode().isEmpty() ? "(не выбран)" : mode())
                + ", BLE " + prefs.getBoolean("ble", false)
                + ", mac " + prefs.getString("mac", "-")
                + ", ip " + prefs.getString("ip", "-") + ":" + prefs.getInt("port", 0));
        ActLog.add("  приборы: стиль " + themeName(NeedleGauge.theme) + " (" + NeedleGauge.theme + ")"
                + ", цвет подсветки " + ActLog.color(NeedleGauge.accent)
                + ", подсветка вокруг прибора " + NeedleGauge.outerGlow
                + ", объём " + NeedleGauge.depth3d);
        ActLog.add("  тема панели: " + pt().name);
        ActLog.add("  сигналы: предупреждение «" + warnVoice().name
                + "», неисправность «" + faultVoice().name + "»");
        logAudioLevels("при запуске");
        ActLog.add("  фон панели: цвет " + (panelBgColor == PANEL_BG_DEFAULT
                ? "по умолчанию" : ActLog.color(panelBgColor))
                + ", прозрачность " + Math.round(panelBgAlpha / 255f * 100) + "%"
                + ", слой " + layerName(panelBgLayer));
        ActLog.add("  прочее: следить за ошибками " + prefs.getBoolean("dtc_auto", true)
                + ", папка для логов " + (prefs.getString("log_tree_uri", null) != null ? "выбрана" : "нет")
                + ", доп. параметры между приборами " + prefs.getString("gap_ids", "-"));
    }

    private static String themeName(int t) {
        switch (t) {
            case NeedleGauge.THEME_CHROME: return "Хром";
            case NeedleGauge.THEME_DEFI: return "Defi";
            case NeedleGauge.THEME_MEDUSA: return "Medusa";
            case NeedleGauge.THEME_RED: return "Красный";
            case NeedleGauge.THEME_WHITE: return "Белый";
            case NeedleGauge.THEME_STI: return "STI";
            case NeedleGauge.THEME_GRADIENT: return "Градиент";
            case NeedleGauge.THEME_CLEAN: return "Чистый";
            case NeedleGauge.THEME_DOTTED: return "Пунктир";
            default: return "неизвестный";
        }
    }

    private static String layerName(int l) {
        switch (l) {
            case LAYER_CARBON: return "Карбон";
            case LAYER_BRUSHED: return "Шлифованный металл";
            case LAYER_PERF: return "Перфорация";
            default: return "нет";
        }
    }

    /** Диалог настройки фона экрана («табличка»): цвет, декоративный слой, прозрачность. */
    private void showPanelBgDialog() {
        final String[] colorNames = {"По умолчанию", "Графит", "Синий", "Красный",
                "Фиолетовый", "Зелёный", "Янтарный", "Бирюзовый"};
        final int[] colorValues = {PANEL_BG_DEFAULT, 0xFF3A4249, 0xFF1E5FBF, 0xFFC8171C,
                0xFF7A3FD6, 0xFF1F9E55, 0xFFCC8A1A, 0xFF1FA6A0};
        final String[] layerNames = {"Нет", "Карбон", "Шлифованный металл", "Перфорация"};
        final int[] layerValues = {LAYER_NONE, LAYER_CARBON, LAYER_BRUSHED, LAYER_PERF};

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        content.setPadding(pad, dp(10), pad, 0);

        content.addView(sectionLabel("Цвет фона"));
        HorizontalScrollView colorScroll = new HorizontalScrollView(this);
        colorScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout colorRow = new LinearLayout(this);
        colorRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < colorNames.length; i++) {
            final int cv = colorValues[i];
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            col.setPadding(dp(8), dp(4), dp(8), dp(4));
            View dot = new View(this);
            GradientDrawable dbg = new GradientDrawable();
            dbg.setShape(GradientDrawable.OVAL);
            dbg.setColor(cv == PANEL_BG_DEFAULT ? 0xFF12161B : cv);
            dbg.setStroke(dp(1), 0xFF4A535C);
            dot.setBackground(dbg);
            col.addView(dot, new LinearLayout.LayoutParams(dp(26), dp(26)));
            TextView lbl = new TextView(this);
            lbl.setText(colorNames[i]);
            lbl.setTextColor(0xFFB8C2CC);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            lbl.setGravity(Gravity.CENTER);
            lbl.setPadding(0, dp(3), 0, 0);
            col.addView(lbl);
            final String cn = colorNames[i];
            col.setOnClickListener(v -> {
                ActLog.tap("фон панели, цвет «" + cn + "»");
                ActLog.set("цвет фона панели",
                        panelBgColor == PANEL_BG_DEFAULT ? "по умолчанию" : ActLog.color(panelBgColor),
                        cv == PANEL_BG_DEFAULT ? "по умолчанию" : ActLog.color(cv));
                panelBgColor = cv;
                prefs.edit().putInt("panel_bg_color", panelBgColor).apply();
                applyPanelBackground();
                ActLog.act("фон перерисован (прозрачность "
                        + Math.round(panelBgAlpha / 255f * 100) + "%, слой " + layerName(panelBgLayer) + ")");
            });
            colorRow.addView(col);
        }
        colorScroll.addView(colorRow);
        content.addView(colorScroll);

        content.addView(sectionLabel("Декоративный слой"));
        HorizontalScrollView layerScroll = new HorizontalScrollView(this);
        layerScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout layerRow = new LinearLayout(this);
        layerRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < layerNames.length; i++) {
            final int lv = layerValues[i];
            TextView btn = new TextView(this);
            btn.setText(layerNames[i]);
            btn.setTextColor(0xFFE6ECF2);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            btn.setPadding(dp(14), dp(8), dp(14), dp(8));
            GradientDrawable bbg = new GradientDrawable();
            bbg.setColor(0xFF1A2027);
            bbg.setStroke(dp(1), 0xFF3A4249);
            bbg.setCornerRadius(dp(8));
            btn.setBackground(bbg);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.setMargins(0, 0, dp(8), 0);
            btn.setOnClickListener(v -> {
                ActLog.tap("фон панели, слой «" + layerName(lv) + "»");
                ActLog.set("слой фона панели", layerName(panelBgLayer), layerName(lv));
                panelBgLayer = lv;
                prefs.edit().putInt("panel_bg_layer", panelBgLayer).apply();
                applyPanelBackground();
                ActLog.act("фон перерисован со слоем " + layerName(panelBgLayer));
            });
            layerRow.addView(btn, blp);
        }
        layerScroll.addView(layerRow);
        content.addView(layerScroll);

        content.addView(sectionLabel("Прозрачность"));
        SeekBar seek = new SeekBar(this);
        seek.setMax(100);
        seek.setProgress(Math.round(panelBgAlpha / 255f * 100));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser) return;
                panelBgAlpha = Math.round(progress / 100f * 255);
                applyPanelBackground();
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                ActLog.tap("ползунок прозрачности фона (с "
                        + Math.round(panelBgAlpha / 255f * 100) + "%)");
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                prefs.edit().putInt("panel_bg_alpha", panelBgAlpha).apply();
                // пишем только результат, а не каждое движение пальца, иначе журнал зальёт
                ActLog.set("прозрачность фона панели", "—", sb.getProgress() + "%");
            }
        });
        content.addView(seek);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(content);

        new AlertDialog.Builder(this)
                .setTitle("Фон панели")
                .setView(scroll)
                .setPositiveButton("Готово", null)
                .show();
    }

    private TextView sectionLabel(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFF8C959D);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setPadding(0, dp(14), 0, dp(6));
        return t;
    }

    /** Собирает фон экрана («табличка») по текущим настройкам цвета, прозрачности и слоя. */
    private Drawable buildPanelBackground() {
        GradientDrawable grad = new GradientDrawable();
        grad.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        grad.setGradientCenter(0.5f, 0.38f);
        grad.setGradientRadius(getResources().getDisplayMetrics().widthPixels * 0.62f);
        float a = panelBgAlpha / 255f;
        PanelTheme t = pt();
        if (panelBgColor == PANEL_BG_DEFAULT) {
            // фон темы: светлое пятно по центру, приборы «висят» в глубине;
            // ползунок приглушает это пятно, на 0% остаётся ровный край темы
            grad.setColors(new int[]{blend(t.bgOuter, t.bgInner, a),
                    blend(t.bgOuter, t.bgMid, a), t.bgOuter});
        } else {
            int inner = blend(t.bgMid, panelBgColor, a);
            int mid = blend(t.bgMid, panelBgColor, a * 0.35f);
            grad.setColors(new int[]{inner, mid, t.bgOuter});
        }
        if (panelBgLayer == LAYER_NONE) return grad;
        Drawable tex = buildPanelLayer(panelBgLayer);
        return new LayerDrawable(new Drawable[]{grad, tex});
    }

    private void applyPanelBackground() {
        if (root != null) root.setBackground(buildPanelBackground());
    }

    private static int blend(int base, int c, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int br = (base >> 16) & 0xFF, bg = (base >> 8) & 0xFF, bb = base & 0xFF;
        int cr = (c >> 16) & 0xFF, cg = (c >> 8) & 0xFF, cb = c & 0xFF;
        int r = Math.round(br + (cr - br) * t);
        int g = Math.round(bg + (cg - bg) * t);
        int b = Math.round(bb + (cb - bb) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Декоративный слой поверх фона — тайловая текстура (карбон / шлиф. металл / перфорация). */
    private Drawable buildPanelLayer(int layer) {
        int size = dp(28);
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int baseAlpha = Math.max(16, Math.round(panelBgAlpha * 0.22f));
        if (layer == LAYER_CARBON) {
            p.setStrokeWidth(Math.max(1f, dp(1)));
            p.setColor(0xFFFFFFFF);
            p.setAlpha(baseAlpha);
            for (float off = -size; off < size * 2; off += dp(5)) {
                c.drawLine(off, -size, off + size, size * 2, p);
            }
            p.setColor(0xFF000000);
            p.setAlpha(Math.round(baseAlpha * 0.9f));
            for (float off = -size; off < size * 2; off += dp(5)) {
                c.drawLine(off + size, -size, off, size * 2, p);
            }
        } else if (layer == LAYER_BRUSHED) {
            for (int y = 0; y < size; y += dp(2)) {
                boolean light = ((y / Math.max(1, dp(2))) % 2) == 0;
                p.setColor(0xFFFFFFFF);
                p.setAlpha(light ? baseAlpha : Math.round(baseAlpha * 0.35f));
                c.drawLine(0, y, size, y, p);
            }
        } else if (layer == LAYER_PERF) {
            p.setColor(0xFF000000);
            p.setAlpha(Math.round(baseAlpha * 1.4f));
            float step = size / 3f;
            for (float y = step / 2f; y < size; y += step) {
                for (float x = step / 2f; x < size; x += step) {
                    c.drawCircle(x, y, Math.max(1f, dp(1) * 0.6f), p);
                }
            }
        }
        BitmapDrawable bd = new BitmapDrawable(getResources(), bmp);
        bd.setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        return bd;
    }

    /** Фон плитки: тёмная панель с короткой светящейся чертой цвета подсветки сверху. */
    /**
     * Объёмная плитка: снизу лежит фаска — градиент от светлой кромки сверху к тёмной опоре снизу,
     * поверх неё с отступом само лицо. Отступ снизу больше, чем сверху, поэтому плитка выглядит
     * приподнятой, а не просто обведённой рамкой. Сверху — короткая полоска цветом подсветки.
     */
    private Drawable tileBackground() {
        PanelTheme t = pt();
        GradientDrawable bevel = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{t.tileEdge, t.tileRim, t.tileFoot});
        bevel.setCornerRadius(dp(10));
        GradientDrawable face = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{t.faceTop, t.faceMid, t.faceBottom});
        face.setCornerRadius(dp(9));
        GradientDrawable glow = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{NeedleGauge.accent & 0x00FFFFFF, NeedleGauge.accent, NeedleGauge.accent & 0x00FFFFFF});
        LayerDrawable ld = new LayerDrawable(new Drawable[]{bevel, face, glow});
        ld.setLayerInset(1, dp(1), dp(1), dp(1), dp(2));
        ld.setLayerGravity(2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        ld.setLayerHeight(2, dp(2));
        ld.setLayerWidth(2, dp(110));
        return ld;
    }

    /** Текущая тема оформления панели. */
    private PanelTheme pt() {
        return PanelTheme.get(panelThemeIndex);
    }

    /** Плоская кнопка с тонкой рамкой — без системной «подушки». */
    private Button flatButton(String title) {
        Button b = new Button(this);
        b.setText(title);
        b.setAllCaps(true);
        b.setTextColor(pt().btnText);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        b.setLetterSpacing(0.08f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pt().btnFill);
        bg.setStroke(dp(1), pt().btnStroke);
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

    /** Компактная квадратная кнопка-иконка верхней панели (без подписи — глиф-символ). */
    private Button iconButton(String glyph) {
        Button b = new Button(this);
        b.setText(glyph);
        b.setAllCaps(false);
        b.setTextColor(pt().btnText);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pt().btnFill);
        bg.setStroke(dp(1), pt().btnStroke);
        bg.setCornerRadius(dp(6));
        b.setBackground(bg);
        b.setStateListAnimator(null);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(dp(40));
        b.setMinimumWidth(dp(40));
        b.setPadding(dp(8), dp(7), dp(8), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(6), 0, 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** Сворачивает/разворачивает верхнюю панель кнопок — освобождает место приборам в режиме езды. */
    private void toggleToolbar() {
        boolean expanded = top.getVisibility() == View.VISIBLE;
        ActLog.tap(expanded ? "кнопка — свернуть верхнюю панель" : "кнопка — открыть верхнюю панель");
        top.setVisibility(expanded ? View.GONE : View.VISIBLE);
        miniDot.setVisibility(expanded ? View.VISIBLE : View.GONE);
        // кнопка остаётся на месте, меняется только стрелка: свернуть ▲ / развернуть ▼
        collapseHandle.setText(expanded ? "▼" : "▲");
        applyDialScale();
    }

    /**
     * Приборы крупнее, когда верхняя панель свёрнута. Одной освободившейся высоты для этого мало:
     * три прибора стоят в ряд, ширина ячейки задана раскладкой и не меняется, а диаметр берётся
     * по меньшей стороне ячейки — то есть по ширине. Поэтому при открытой панели циферблаты
     * поджимаются внутри своих ячеек, а при свёрнутой разворачиваются во всю ячейку.
     */
    private void applyDialScale() {
        boolean open = toolbarOpen();
        float scale = open ? DIAL_SCALE_COMPACT : 1f;
        for (NeedleGauge g : dial) if (g != null) g.setSizeScale(scale);

        // Строка из двух плиток живёт в пустоте под приборами и поднята туда отрицательным
        // отступом. Когда циферблаты разворачиваются, этой пустоты становится меньше — значит
        // и поднимать плитки надо слабее, иначе они залезут на нижний край приборов.
        if (gapRow != null && gapRow.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) gapRow.getLayoutParams();
            int want = -dp(open ? GAP_RISE_COMPACT : GAP_RISE_WIDE);
            if (lp.topMargin != want) {
                lp.topMargin = want;
                gapRow.setLayoutParams(lp);
            }
        }
        for (int i = 0; i < gapCell.length; i++) {
            if (gapCell[i] == null || gapCell[i].getChildCount() == 0) continue;
            View box = gapCell[i].getChildAt(0);
            LinearLayout.LayoutParams want = gapTileParams();
            LinearLayout.LayoutParams has = (LinearLayout.LayoutParams) box.getLayoutParams();
            if (has == null || has.width != want.width) box.setLayoutParams(want);
        }
    }

    /** Небольшая кнопка-плашка со стрелкой: свернуть панель или развернуть обратно. */
    private TextView smallHandle(String glyph) {
        TextView t = new TextView(this);
        t.setText(glyph);
        t.setTextColor(pt().btnText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        t.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pt().faceTop);
        bg.setStroke(dp(1), pt().tileRim);
        bg.setCornerRadius(dp(8));
        t.setBackground(bg);
        return t;
    }

    /** Показывает/прячет компактную панель выбора стиля приборов. Приборы остаются видны выше неё. */
    private void toggleStylePanel() {
        boolean shown = stylePanel.getVisibility() == View.VISIBLE;
        ActLog.tap(shown ? "кнопка 🎨 — закрыть выбор стиля" : "кнопка 🎨 — открыть выбор стиля");
        stylePanel.setVisibility(shown ? View.GONE : View.VISIBLE);
    }

    /** Один образец стиля в панели переключения — кружок цвета ободка + короткая подпись. */
    private View styleSwatch(String name, int ringColor, int themeId) {
        return styleSwatch(name, ringColor, themeId, null);
    }

    /** Перегрузка с градиентом в кружке-образце (для стиля с переходом цвета по ободку). */
    private View styleSwatch(String name, int ringColor, int themeId, int[] gradientColors) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        int pad = dp(8);
        col.setPadding(pad, dp(6), pad, dp(6));
        View dot = new View(this);
        GradientDrawable dbg;
        if (gradientColors != null) {
            dbg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, gradientColors);
        } else {
            dbg = new GradientDrawable();
            dbg.setColor(ringColor);
        }
        dbg.setShape(GradientDrawable.OVAL);
        dbg.setStroke(dp(1), 0xFF000000);
        dot.setBackground(dbg);
        col.addView(dot, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView label = new TextView(this);
        label.setText(name);
        label.setTextColor(0xFFB8C2CC);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, dp(3), 0, 0);
        col.addView(label);
        col.setOnClickListener(v -> {
            ActLog.tap("стиль приборов «" + name + "»");
            ActLog.set("стиль приборов", themeName(NeedleGauge.theme), themeName(themeId));
            NeedleGauge.theme = themeId;
            prefs.edit().putInt("gauge_theme", themeId).apply();
            if (themeId == NeedleGauge.THEME_MEDUSA) {
                ActLog.set("цвет подсветки (вместе со стилем Medusa)",
                        ActLog.color(NeedleGauge.accent), ActLog.color(0xFFFF7A1E));
                NeedleGauge.accent = 0xFFFF7A1E;
                prefs.edit().putInt("accent", NeedleGauge.accent).apply();
            }
            for (NeedleGauge g : dial) g.invalidate();
            buildTiles(lastLink);
            updatePeakBoostDisplay();
            for (Map.Entry<Integer, Double> e : new ArrayList<>(lastValues.entrySet())) show(e.getKey(), e.getValue(), null);
            ActLog.act("применён стиль " + themeName(NeedleGauge.theme)
                    + ", перерисовано приборов: " + dial.length);
        });
        return col;
    }

    /** Компактная (не на весь экран) панель переключения стиля приборов, с горизонтальной прокруткой. */
    private HorizontalScrollView buildStylePanel() {
        HorizontalScrollView sc = new HorizontalScrollView(this);
        sc.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(depthToggle());
        row.addView(styleSwatch("Хром", 0xFF3C4248, NeedleGauge.THEME_CHROME));
        row.addView(styleSwatch("Defi", 0xFF1A1D21, NeedleGauge.THEME_DEFI));
        row.addView(styleSwatch("Medusa", 0xFF2B2E26, NeedleGauge.THEME_MEDUSA));
        row.addView(styleSwatch("Красный", 0xFFC8171C, NeedleGauge.THEME_RED));
        row.addView(styleSwatch("Белый", 0xFFE8ECF0, NeedleGauge.THEME_WHITE));
        row.addView(styleSwatch("STI", 0xFFE02020, NeedleGauge.THEME_STI));
        row.addView(styleSwatch("Градиент", 0, NeedleGauge.THEME_GRADIENT,
                new int[]{0xFF2E9CFF, 0xFFE24B4A}));
        row.addView(styleSwatch("Чистый", 0xFFE8ECF0, NeedleGauge.THEME_CLEAN));
        row.addView(styleSwatch("Пунктир", 0xFF8C959D, NeedleGauge.THEME_DOTTED));
        sc.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF0E1216);
        bg.setStroke(dp(1), 0xFF2A323A);
        bg.setCornerRadius(dp(8));
        sc.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, 0);
        sc.setLayoutParams(lp);
        return sc;
    }

    /** Галочка «Объём» в той же полосе, что и стили: объём накладывается поверх любого стиля. */
    private TextView depthToggle() {
        final TextView t = new TextView(this);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        t.setPadding(dp(10), dp(8), dp(10), dp(8));
        depthBtn = t;
        refreshDepthToggle();
        t.setOnClickListener(v -> {
            NeedleGauge.depth3d = !NeedleGauge.depth3d;
            prefs.edit().putBoolean("depth_3d", NeedleGauge.depth3d).apply();
            ActLog.set("объём приборов", NeedleGauge.depth3d ? "выключен" : "включён",
                    NeedleGauge.depth3d ? "включён" : "выключен");
            refreshDepthToggle();
            for (NeedleGauge g : dial) g.invalidate();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(6), dp(6), dp(10), dp(6));
        t.setLayoutParams(lp);
        return t;
    }

    private void refreshDepthToggle() {
        if (depthBtn == null) return;
        boolean on = NeedleGauge.depth3d;
        depthBtn.setText(on ? "☑ Объём" : "☐ Объём");
        depthBtn.setTextColor(on ? 0xFFE6EDF3 : 0xFF93A0AC);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(on ? 0xFF1A2530 : 0xFF13171B);
        bg.setStroke(dp(1), on ? (NeedleGauge.accent & 0x00FFFFFF) | 0xFF000000 : 0xFF2A323A);
        bg.setCornerRadius(dp(8));
        depthBtn.setBackground(bg);
    }

    /** Обновляет вид кнопки REC/СТОП: серый значок в покое, красный с подсветкой во время записи. */
    private void setRecordingUi(boolean on) {
        recBtn.setTextColor(on ? 0xFFFF4040 : 0xFFE6EDF3);
        ((GradientDrawable) recBtn.getBackground()).setStroke(dp(1), on ? 0xFFFF2D2D : 0xFF2A323A);
        recBtn.setShadowLayer(on ? dp(8) : 0, 0, 0, 0xFFFF2D2D);
        stopBtn.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    // ---------- два дополнительных параметра между приборами (в зазорах 1↔2 и 2↔3) ----------

    /**
     * Строка с двумя доп. параметрами — обычный горизонтальный ряд (НЕ наложение поверх приборов),
     * со своей фиксированной высотой между приборами и плитками. Три одинаковых по весу
     * "пустых" промежутка (Space) вокруг двух вставок математически ставят первую вставку ровно
     * на границу между 1-м и 2-м прибором (1/3 ширины), а вторую — между 2-м и 3-м (2/3 ширины),
     * без какой-либо зависимости от реальных размеров/положения приборов во время разметки —
     * поэтому вставки не могут "потеряться" из-за таймингов измерения или обрезки по границам.
     */
    /**
     * Строка двух доп. параметров точно под зазорами между приборами.
     * <p>
     * Раньше это были три распорки равного веса, и плитка вставала не в центр зазора, а примерно
     * на 28 dp левее: при ширине плитки T распорка получается W/3 − 2T/3, а для центра нужно
     * W/3 − T/2. Теперь ряд повторяет раскладку приборов и сдвинут на половину ячейки: распорка
     * 0,5 + ячейка 1 + ячейка 1 + распорка 0,5. Центры ячеек приходятся ровно на W/3 и 2W/3 —
     * то есть на середины зазоров, при любой ширине экрана.
     */
    private LinearLayout buildGapRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        gapTile[0] = makeGapTile(0);
        gapTile[1] = makeGapTile(1);
        row.addView(spacer(0.5f));
        for (int i = 0; i < 2; i++) {
            gapCell[i] = new LinearLayout(this);
            gapCell[i].setOrientation(LinearLayout.HORIZONTAL);
            gapCell[i].setGravity(Gravity.CENTER);
            unclip(gapCell[i]);
            gapCell[i].addView(gapTile[i].box, gapTileParams());
            row.addView(gapCell[i], new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        row.addView(spacer(0.5f));
        return row;
    }

    /** Размер доп. плитки между приборами: широкая, чтобы название и значение читались на ходу. */
    private LinearLayout.LayoutParams gapTileParams() {
        // пропорции примерно как у нижних плиток (ширина к высоте около 2:1), а не вытянутая полоса.
        // Со свёрнутой панелью приборы крупнее, и плитки расширяются вместе с ними.
        return new LinearLayout.LayoutParams(dp(toolbarOpen() ? 136 : 150),
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private boolean toolbarOpen() {
        return top == null || top.getVisibility() == View.VISIBLE;
    }

    private View spacer(float weight) {
        View s = new View(this);
        s.setLayoutParams(new LinearLayout.LayoutParams(0, 1, weight));
        return s;
    }

    /** Пересобирает одну из двух вставок (при выборе параметра долгим нажатием), на том же месте в строке. */
    private void refreshGapTile(final int slot) {
        ActLog.act("доп. параметр между приборами, место " + (slot + 1) + ": "
                + Params.get(gapIds[slot]).name);
        Tile t = makeGapTile(slot);
        gapTile[slot] = t;
        // плитка живёт внутри своей ячейки-центровщика, её и меняем
        gapCell[slot].removeAllViews();
        gapCell[slot].addView(t.box, gapTileParams());
        Double v = lastValues.get(gapIds[slot]);
        if (v != null) t.value.setText(String.format(Locale.US, "%." + t.decimals + "f", v));
    }

    private void saveGapIds() {
        prefs.edit().putString("gap_ids", gapIds[0] + "," + gapIds[1]).apply();
    }

    /** Маленькая плитка-вставка: имя, значение и единица — компактнее обычной нижней плитки. */
    private Tile makeGapTile(final int slot) {
        Params.P q = Params.get(gapIds[slot]);
        Tile t = new Tile();
        t.decimals = q.dec;
        t.box = new LinearLayout(this);
        t.box.setOrientation(LinearLayout.VERTICAL);
        t.box.setGravity(Gravity.CENTER);
        t.box.setBackground(tileBackground());
        // отступы и шрифты как у нижних плиток, чтобы форма была такой же, а не вытянутой полосой
        t.box.setPadding(dp(6), dp(6), dp(6), dp(8));

        TextView name = new TextView(this);
        name.setText(q.name);
        name.setAllCaps(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setLetterSpacing(0.06f);
        name.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        name.setTextColor(pt().label);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(1);
        t.box.addView(name);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_HORIZONTAL);
        t.value = new TextView(this);
        t.value.setText("– –");
        t.value.setTextColor(pt().value);
        t.value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        t.value.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        t.value.setMaxLines(1);
        t.value.setIncludeFontPadding(false);
        t.value.setShadowLayer(dp(9), 0, 0, (NeedleGauge.accent & 0x00FFFFFF) | 0xB0000000);
        row.addView(t.value);
        t.unit = new TextView(this);
        t.unit.setText(q.unit);
        t.unit.setTextColor(pt().unit);
        t.unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.unit.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        t.unit.setPadding(dp(5), 0, 0, 0);
        t.unit.setMaxLines(1);
        row.addView(t.unit);
        t.box.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // вставки тащатся так же, как приборы и нижние плитки, — см. installDrag
        installDrag(t.box, KIND_GAP, slot,
                () -> chooseParam("Что показывать здесь", true,
                        id -> placeParam(new Spot(KIND_GAP, slot), id)),
                () -> silenceAlarm(gapIds[slot]));
        return t;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Переключает экран между приборами и графиками. */
    private void setGraphMode(boolean on) {
        ActLog.act(on ? "переключено на графики" : "переключено на приборы");
        graphMode = on;
        gaugesBox.setVisibility(on ? View.GONE : View.VISIBLE);
        gapRow.setVisibility(on ? View.GONE : View.VISIBLE);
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

    // ---------- раскладка приборов (фиксированная: 3 одинаковых прибора в ряд) ----------

    /** Пересоздаёт сами View приборов — всегда ровно 3, одинакового размера, минимальный зазор между ними. */
    private void rebuildGauges() {
        gaugesBox.removeAllViews();
        int n = 3;
        dial = new NeedleGauge[n];
        dialId = new int[n];
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        unclip(row);
        int gap = dp(2);
        for (int slot = 0; slot < n; slot++) {
            NeedleGauge g = new NeedleGauge(this);
            dial[slot] = g;
            installDialDrag(slot);
            LinearLayout.LayoutParams glp =
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            glp.leftMargin = slot == 0 ? 0 : gap;
            glp.rightMargin = slot == n - 1 ? 0 : gap;
            row.addView(g, glp);
        }
        gaugesBox.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        applyDialScale();
        runSelfTest();
    }

    /**
     * Стрелки синхронно уходят на конец шкалы и возвращаются — проверка приборов при запуске.
     * Задержка общая для всех трёх, поэтому они идут в ногу. Только при запуске программы:
     * свернул и развернул обратно — теста нет.
     */
    private void runSelfTest() {
        if (selfTestDone) return;
        selfTestDone = true;
        ActLog.act("тест стрелок при запуске");
        for (NeedleGauge g : dial) if (g != null) g.selfTest(300);
    }

    /** Полный список параметров приборов — ровно три, из текущего профиля. */
    private int[] fullDialIds(CarLink link) {
        return profiles.dials(has(link));
    }

    /** Меняет параметр на приборе — через профиль. */
    private void setDialId(int slot, int id) {
        profiles.setDial(slot, id);
        saveProfiles();
    }

    /** Раскладывает экран по текущему профилю: приборы и плитки. */
    private void applyProfile(CarLink link) {
        lastLink = link;
        // после перестановки параметра прибор/плитка другие — гасить их надо заново
        blanked.clear();
        int[] d = fullDialIds(link);
        System.arraycopy(d, 0, dialId, 0, Math.min(d.length, dialId.length));
        for (int i = 0; i < dial.length; i++) {
            Params.P q = Params.get(dialId[i]);
            dial[i].configure(q.dial, q.unit, q.min, q.max, q.major, q.minor, q.div, q.labelDec, q.dec, zoneOf(q));
            // удержание пика на цифровом табло — только там, где сейчас показан наддув
            dial[i].setPeakHold(q.id == Ids.BOOST);
        }
        buildTiles(link);
        updatePeakBoostDisplay();
        profileBtn.setContentDescription("Профиль: " + profiles.cur().name);
        // сразу показываем то, что уже известно, не дожидаясь следующего опроса
        for (Map.Entry<Integer, Double> e : new ArrayList<>(lastValues.entrySet())) {
            show(e.getKey(), e.getValue(), null);
        }
        ActLog.act("на экране: приборы " + Params.get(dialId[0]).name + " / "
                + Params.get(dialId[1]).name + " / " + Params.get(dialId[2]).name
                + ", плиток " + tiles.size() + ", профиль «" + profiles.cur().name + "»");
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
                unclip(row);
                tilesBox.addView(row, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            }
            final int tileId = shown.get(i);
            Params.P q = Params.get(tileId);
            Tile tile = tileId == Ids.PEAK_BOOST ? makePeakBoostTile() : makeTile(q.name, q.unit, q.dec);
            tile.id = tileId;
            tiles.add(tile);
            installTileDrag(tiles.size() - 1);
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
        chooseParam(title, false, pick);
    }

    /**
     * @param includePeakBoost «Пик наддув» — составная плитка (значение + обороты), её нельзя
     *                         поставить на круглый прибор или график, только на плитку.
     */
    private void chooseParam(String title, boolean includePeakBoost, final Pick pick) {
        chooseParam(title, includePeakBoost, true, pick);
    }

    /**
     * Выбор параметра. По умолчанию показываем рабочий набор — то, что человек сам отметил
     * в «Проверке параметров» как реально идущее с его машины. Полный список открывается
     * последним пунктом: на разных Subaru набор разный, и навязывать общий список незачем.
     */
    private void chooseParam(String title, boolean includePeakBoost, boolean onlyWork, final Pick pick) {
        final List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Params.P q : Params.ALL) {
            if (lastLink != null && !lastLink.has(q.id)) continue;
            if (!includePeakBoost && q.id == Ids.PEAK_BOOST) continue;
            if (onlyWork && !workParams.contains(q.id)) continue;
            ids.add(q.id);
            String mark = lastSeenAt.containsKey(q.id) ? "▶ " : "   ";
            names.add(mark + (q.unit.isEmpty() ? q.name : q.name + ", " + q.unit));
        }
        if (onlyWork) names.add("Показать все параметры…");
        final boolean more = onlyWork;
        new AlertDialog.Builder(this)
                .setTitle(onlyWork ? title + " — рабочие" : title + " — все")
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    if (more && which == ids.size()) {
                        chooseParam(title, includePeakBoost, false, pick);
                        return;
                    }
                    pick.pick(ids.get(which));
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void slotMenu(final int slot) {
        String[] items = {"Заменить параметр", "Критическое значение"};
        new AlertDialog.Builder(this)
                .setTitle(Params.get(dialId[slot]).name)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        chooseParam("Что показывать на этом приборе",
                                id -> placeParam(new Spot(KIND_DIAL, slot), id));
                    } else {
                        editLimit(dialId[slot]);
                    }
                })
                .show();
    }

    private void tileMenu(final int pos) {
        if (pos < 0 || pos >= tiles.size()) return;
        final int tileId = tiles.get(pos).id;
        String[] items = {"Заменить параметр", "Критическое значение", "Убрать плитку"};
        new AlertDialog.Builder(this)
                .setTitle(Params.get(tileId).name)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        chooseParam("Что показывать на этой плитке", true,
                                id -> placeParam(new Spot(KIND_TILE, pos), id));
                    } else if (which == 1) {
                        editLimit(tileId);
                    } else {
                        // убираем именно эту плитку, а не первую с таким параметром
                        List<Integer> order = new ArrayList<>(profiles.tiles(has(lastLink)));
                        if (pos < order.size()) order.remove(pos);
                        profiles.setTiles(order);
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
    /** Круглый прибор: тот же жест, что и у плиток, — см. installDrag. */
    private void installDialDrag(final int slot) {
        if (dial[slot] == null) return;
        installDrag(dial[slot], KIND_DIAL, slot,
                () -> slotMenu(slot),
                // короткий тап по сработавшему прибору — заглушить звук, пульсацию оставить
                () -> silenceAlarm(dialId[slot]));
    }

    // ---------- перетаскивание: приборы, вставки и нижние плитки, всё между собой ----------

    private static final int KIND_DIAL = 0, KIND_GAP = 1, KIND_TILE = 2;

    /** Время удержания, после которого плитка «берётся в руку». */
    private static final long LIFT_MS = 450;

    /** Место на экране, откуда или куда тащат. Для KIND_TILE index — это id параметра. */
    private static final class Spot {
        final int kind, index;

        Spot(int kind, int index) {
            this.kind = kind;
            this.index = index;
        }
    }

    private View spotView(Spot s) {
        switch (s.kind) {
            case KIND_DIAL:
                return s.index < dial.length ? dial[s.index] : null;
            case KIND_GAP:
                return s.index < gapTile.length && gapTile[s.index] != null ? gapTile[s.index].box : null;
            default:
                return s.index >= 0 && s.index < tiles.size() ? tiles.get(s.index).box : null;
        }
    }

    private int spotParam(Spot s) {
        switch (s.kind) {
            case KIND_DIAL:
                return dialId[s.index];
            case KIND_GAP:
                return gapIds[s.index];
            default:
                return s.index >= 0 && s.index < tiles.size() ? tiles.get(s.index).id : -1;
        }
    }

    /** Все места, куда сейчас можно бросить параметр. */
    private List<Spot> allSpots() {
        List<Spot> out = new ArrayList<>();
        if (!graphMode) {
            for (int i = 0; i < dial.length; i++) {
                if (dial[i] != null && dial[i].getVisibility() == View.VISIBLE) out.add(new Spot(KIND_DIAL, i));
            }
            if (gapRow != null && gapRow.getVisibility() == View.VISIBLE) {
                for (int i = 0; i < gapTile.length; i++) {
                    if (gapTile[i] != null) out.add(new Spot(KIND_GAP, i));
                }
            }
            for (int i = 0; i < tiles.size(); i++) out.add(new Spot(KIND_TILE, i));
        }
        return out;
    }

    /**
     * Место под пальцем. Сначала то, внутрь чего попали, иначе ближайшее по центру, но не дальше
     * собственной ширины — чтобы бросок мимо всего не прилипал к случайной плитке на другом конце.
     */
    private Spot spotAt(float rawX, float rawY, View self) {
        Spot best = null;
        float bestD = Float.MAX_VALUE;
        int[] loc = new int[2];
        for (Spot s : allSpots()) {
            View v = spotView(s);
            if (v == null || v == self || v.getWidth() == 0) continue;
            v.getLocationOnScreen(loc);
            float l = loc[0], t = loc[1], w = v.getWidth(), h = v.getHeight();
            if (rawX >= l && rawX <= l + w && rawY >= t && rawY <= t + h) return s;
            float d = (float) Math.hypot(l + w / 2f - rawX, t + h / 2f - rawY);
            if (d < bestD && d < Math.max(w, h)) {
                bestD = d;
                best = s;
            }
        }
        return best;
    }

    /** Меняет местами параметры двух мест — какими бы они ни были. */
    /**
     * Меняет местами параметры двух мест — какими бы они ни были. Плитки адресуются своим
     * местом в ряду, поэтому один и тот же параметр спокойно стоит хоть на всех сразу.
     */
    private void swapSpots(Spot a, Spot b) {
        int pa = spotParam(a), pb = spotParam(b);
        if (pa < 0 || pb < 0) return;
        // Плитку отпустили там же, откуда взяли, или на такой же параметр: местами меняться нечему,
        // а сообщение «поменял Температуру ОЖ с Температурой ОЖ» выглядит как сбой.
        if (a.kind == b.kind && a.index == b.index) {
            ActLog.act("перетаскивание: вернул «" + Params.get(pa).name + "» на место");
            return;
        }
        String na = Params.get(pa).name, nb = Params.get(pb).name;
        List<Integer> order = new ArrayList<>(profiles.tiles(has(lastLink)));
        if (a.kind == KIND_TILE && b.kind == KIND_TILE) {
            if (a.index >= order.size() || b.index >= order.size()) return;
            java.util.Collections.swap(order, a.index, b.index);
        } else {
            if (a.kind == KIND_TILE && a.index < order.size()) order.set(a.index, pb);
            if (b.kind == KIND_TILE && b.index < order.size()) order.set(b.index, pa);
            if (a.kind == KIND_DIAL) setDialId(a.index, pb);
            if (b.kind == KIND_DIAL) setDialId(b.index, pa);
            if (a.kind == KIND_GAP) gapIds[a.index] = pb;
            if (b.kind == KIND_GAP) gapIds[b.index] = pa;
        }
        profiles.setTiles(order);
        saveGapIds();
        saveProfiles();
        applyProfile(lastLink);
        ActLog.act("перетаскивание: «" + na + "» ↔ «" + nb + "»");
        toast("Поменял местами: «" + na + "» ↔ «" + nb + "»");
    }

    /** Ставит параметр на место. Дубли разрешены: один параметр может стоять в нескольких местах. */
    private void placeParam(Spot s, int newId) {
        if (spotParam(s) == newId) return;
        List<Integer> order = new ArrayList<>(profiles.tiles(has(lastLink)));
        if (s.kind == KIND_DIAL) setDialId(s.index, newId);
        else if (s.kind == KIND_GAP) gapIds[s.index] = newId;
        else if (s.index < order.size()) order.set(s.index, newId);
        else return;
        profiles.setTiles(order);
        saveGapIds();
        saveProfiles();
        applyProfile(lastLink);
    }

    /**
     * Перетаскивание в стиле андроида, одно на все три вида плиток.
     *
     * Тап — заглушить звук тревоги. Нажал и повёл — сразу несёшь. Подержал полсекунды не двигая
     * палец — плитка приподнимается (вибро), дальше несёшь её же; отпустил, не сдвинув, —
     * открылось меню. Меню больше не может выскочить посреди переноса.
     *
     * Соседей не трогаем: плитка поднимается над ними через Z, а не через bringToFront, который
     * переставляет детей в разметке — из-за него соседняя плитка и «убегала» в сторону.
     */
    private void installDrag(final View v, final int kind, final int index,
                             final Runnable menu, final Runnable tap) {
        final float[] start = new float[2];
        final boolean[] moved = {false};
        final boolean[] lifted = {false};
        final Spot[] hot = {null};
        final int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        final Runnable lift = () -> {
            if (moved[0] || lifted[0]) return;
            lifted[0] = true;
            pickUp(v);
        };
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    start[0] = ev.getRawX();
                    start[1] = ev.getRawY();
                    moved[0] = false;
                    lifted[0] = false;
                    hot[0] = null;
                    if (view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(true);
                    view.removeCallbacks(lift);
                    view.postDelayed(lift, LIFT_MS);
                    break;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - start[0], dy = ev.getRawY() - start[1];
                    if (!moved[0] && Math.hypot(dx, dy) > slop) {
                        moved[0] = true;
                        view.removeCallbacks(lift);
                        if (!lifted[0]) {
                            lifted[0] = true;
                            pickUp(view);
                        }
                    }
                    if (moved[0]) {
                        view.setTranslationX(dx);
                        view.setTranslationY(dy);
                        Spot now = spotAt(ev.getRawX(), ev.getRawY(), view);
                        if (!sameSpot(now, hot[0])) {
                            markDrop(hot[0], false);
                            markDrop(now, true);
                            hot[0] = now;
                        }
                    }
                    break;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL: {
                    view.removeCallbacks(lift);
                    // флаги снимаем до перестройки экрана: она удаляет эту же вью прямо во время
                    // обработки её касания, система присылает сюда ACTION_CANCEL, и с поднятыми
                    // флагами обмен срабатывал второй раз
                    boolean wasMoved = moved[0], wasLifted = lifted[0];
                    boolean up = ev.getActionMasked() == android.view.MotionEvent.ACTION_UP;
                    moved[0] = false;
                    lifted[0] = false;
                    markDrop(hot[0], false);
                    hot[0] = null;
                    final float rx = ev.getRawX(), ry = ev.getRawY();
                    dropBack(view);
                    if (wasMoved && up) {
                        // координаты берём сейчас: MotionEvent после возврата из обработчика
                        // система переиспользует, внутри post его трогать нельзя
                        view.post(() -> {
                            Spot target = spotAt(rx, ry, view);
                            if (target == null) toast("Недостаточно сдвинули — ничего не поменял");
                            else swapSpots(new Spot(kind, index), target);
                        });
                    } else if (wasLifted && up) {
                        if (menu != null) menu.run();
                    } else if (up && tap != null) {
                        tap.run();
                    }
                    break;
                }
                default:
                    break;
            }
            return true;
        });
    }

    private static boolean sameSpot(Spot a, Spot b) {
        if (a == null || b == null) return a == b;
        return a.kind == b.kind && a.index == b.index;
    }

    /** Плитка «в руке»: короткое вибро, подъём над соседями и лёгкое увеличение. */
    private void pickUp(View v) {
        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        v.setZ(dp(12));
        v.animate().scaleX(1.06f).scaleY(1.06f).alpha(0.92f).setDuration(110).start();
    }

    /** Возврат на место: плитка опускается обратно к соседям. */
    private void dropBack(final View v) {
        v.animate().translationX(0).translationY(0).scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(170).withEndAction(() -> v.setZ(0)).start();
    }

    /** Цель под пальцем слегка поджимается — видно, куда плитка встанет. */
    private void markDrop(Spot s, boolean on) {
        View v = s == null ? null : spotView(s);
        if (v == null) return;
        v.animate().scaleX(on ? 0.93f : 1f).scaleY(on ? 0.93f : 1f).setDuration(110).start();
    }

    /** Разрешает плитке выезжать за пределы своей строки, иначе при переносе её обрезает. */
    private void unclip(ViewGroup g) {
        g.setClipChildren(false);
        g.setClipToPadding(false);
    }

    /** Нижняя плитка: тот же жест, что и у приборов, — см. installDrag. */
    private void installTileDrag(final int pos) {
        if (pos < 0 || pos >= tiles.size()) return;
        final Tile t = tiles.get(pos);
        installDrag(t.box, KIND_TILE, pos,
                () -> tileMenu(pos),
                () -> silenceAlarm(t.id));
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
                    StringBuilder sb = new StringBuilder();
                    for (int id : picked) {
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(Params.get(id).name);
                    }
                    ActLog.set("плитки профиля «" + profiles.cur().name + "»",
                            now.size() + " шт.", picked.size() + " шт. [" + sb + "]");
                    profiles.setTiles(picked);
                    saveProfiles();
                    applyProfile(lastLink);
                })
                .setNeutralButton("Подобрать автоматически", (d, w) -> {
                    ActLog.tap("плитки — подобрать автоматически");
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
    // ---------- проверка протокола: какие параметры машина реально отдаёт ----------

    /** Двигатель только что завёлся или заглох — пишем срез параметров сам, без просьбы. */
    private void noteEngineState() {
        boolean now = engineRunning();
        if (engineWasRunning != null && engineWasRunning == now) return;
        engineWasRunning = now;
        // первому срезу даём пару секунд, чтобы успел прийти хотя бы один полный пакет
        handler.removeCallbacks(auditSnapshot);
        handler.postDelayed(auditSnapshot, 2500);
    }

    private final Runnable auditSnapshot = new Runnable() {
        @Override
        public void run() {
            logParamAudit(engineRunning() ? "двигатель работает" : "зажигание включено, двигатель не работает");
        }
    };

    /** Состояние параметра одной строкой: идёт / молчит / нет в прошивке. */
    private String paramStatus(int id, long now) {
        Long seen = lastSeenAt.get(id);
        if (seen != null && now - seen <= 3000) return "идёт";
        boolean declared = lastLink == null || lastLink.has(id);
        if (seen != null) return "молчит " + ((now - seen) / 1000) + " с";
        return declared ? "объявлен, но молчит" : "нет в прошивке";
    }

    private int statusColor(String st) {
        if (st.startsWith("идёт")) return 0xFF3DD68C;
        if (st.startsWith("нет")) return 0xFF6B7682;
        return 0xFFFFB02E;
    }

    /**
     * Пишет в журнал таблицу: что машина отдаёт прямо сейчас. Вызывается при открытии проверки и
     * сам — при запуске и остановке двигателя, чтобы в журнале остались оба состояния.
     */
    private void logParamAudit(String when) {
        long now = System.currentTimeMillis();
        Double rpm = lastValues.get(Ids.RPM);
        ActLog.add("--- проверка параметров: " + when
                + " (обороты " + (rpm == null ? "нет" : String.format(Locale.US, "%.0f", rpm)) + ") ---");
        int live = 0, mute = 0, absent = 0;
        for (Params.P q : Params.ALL) {
            if (q.id == Ids.PEAK_BOOST) continue;
            String st = paramStatus(q.id, now);
            Double v = lastValues.get(q.id);
            if (st.startsWith("идёт")) live++;
            else if (st.startsWith("нет")) absent++;
            else mute++;
            Integer cnt = seenCount.get(q.id);
            ActLog.add(String.format(Locale.US, "    %-22s %-12s %-22s всего %s",
                    q.name,
                    v == null ? "—" : String.format(Locale.US, "%." + q.dec + "f", v) + (q.unit.isEmpty() ? "" : " " + q.unit),
                    st,
                    cnt == null ? "0" : String.valueOf(cnt)));
        }
        ActLog.add("    итого: идёт " + live + ", молчит " + mute + ", нет в прошивке " + absent);
    }

    /** Экран проверки: две вкладки — дежурные параметры и все, со стрелкой «идёт / молчит». */
    private void showParamAudit() {
        final boolean[] duty = {true};
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(10));

        final LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        final TextView tabDuty = auditTab("Рабочие");
        final TextView tabAll = auditTab("Все параметры");
        tabs.addView(tabDuty);
        tabs.addView(tabAll);
        box.addView(tabs);

        final TextView head = new TextView(this);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        head.setTextColor(0xFF93A0AC);
        head.setPadding(0, dp(8), 0, dp(6));
        box.addView(head);

        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView sc = new ScrollView(this);
        sc.addView(list);
        box.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(300)));

        final Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            list.removeAllViews();
            long now = System.currentTimeMillis();
            Double rpm = lastValues.get(Ids.RPM);
            boolean running = engineRunning();
            head.setText((running ? "Двигатель работает" : "Двигатель не работает")
                    + (rpm == null ? ", оборотов нет" : String.format(Locale.US, ", %.0f об/мин", rpm))
                    + " · ▶ идёт, ○ молчит, · нет в прошивке"
                    + "\nГалочка — взять параметр в рабочие: из них потом выбираются приборы и плитки.");
            tabDuty.setAlpha(duty[0] ? 1f : 0.5f);
            tabAll.setAlpha(duty[0] ? 0.5f : 1f);
            int live = 0, total = 0;
            for (Params.P q : Params.ALL) {
                if (q.id == Ids.PEAK_BOOST) continue;
                if (duty[0] && !workParams.contains(q.id)) continue;
                total++;
                String st = paramStatus(q.id, now);
                if (st.startsWith("идёт")) live++;
                list.addView(auditRow(q, st, lastValues.get(q.id), fill[0]));
            }
            TextView sum = new TextView(this);
            sum.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            sum.setTextColor(0xFF7C8894);
            sum.setPadding(0, dp(8), 0, 0);
            sum.setText("Идёт " + live + " из " + total + " · в рабочих " + workParams.size());
            list.addView(sum);
        };
        tabDuty.setOnClickListener(v -> {
            duty[0] = true;
            fill[0].run();
        });
        tabAll.setOnClickListener(v -> {
            duty[0] = false;
            fill[0].run();
        });
        fill[0].run();

        ActLog.tap("меню «⋮» → Проверка параметров");
        logParamAudit(engineRunning() ? "двигатель работает" : "зажигание включено, двигатель не работает");

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Какие параметры отдаёт машина")
                .setView(box)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Записать в журнал", null)
                .create();
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!dlg.isShowing()) return;
                fill[0].run();
                handler.postDelayed(this, 1000);
            }
        };
        dlg.setOnShowListener(d -> {
            handler.postDelayed(tick, 1000);
            // своя обработка, чтобы окно не закрывалось после записи
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                logParamAudit(engineRunning()
                        ? "двигатель работает (по кнопке)" : "двигатель не работает (по кнопке)");
                toast("Срез параметров записан в журнал");
            });
        });
        dlg.setOnDismissListener(d -> handler.removeCallbacks(tick));
        dlg.show();
    }

    private void loadWorkParams() {
        workParams.clear();
        String saved = prefs.getString("work_params", null);
        if (saved == null || saved.trim().isEmpty()) {
            for (int d : DUTY_PARAMS) workParams.add(d);
            return;
        }
        for (String t : saved.split(",")) {
            try {
                workParams.add(Integer.parseInt(t.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private void saveWorkParams() {
        StringBuilder sb = new StringBuilder();
        for (int id : workParams) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        prefs.edit().putString("work_params", sb.toString()).apply();
    }

    private static boolean inDuty(int id) {
        for (int d : DUTY_PARAMS) if (d == id) return true;
        return false;
    }

    // ---------- проверка машины по полному справочнику RomRaider ----------

    /** Последний результат проверки — чтобы открыть экран снова, не опрашивая машину заново. */
    private SsmScan lastScan;
    /** Отмеченные галочкой записи справочника (идентификаторы вида P12, S4, E36). */
    private final Set<String> pickedDefs = new HashSet<>();
    private AlertDialog scanWait;

    private void loadPickedDefs() {
        pickedDefs.clear();
        String saved = prefs.getString("picked_defs", "");
        for (String s : saved.split(",")) if (!s.trim().isEmpty()) pickedDefs.add(s.trim());
    }

    private void savePickedDefs() {
        StringBuilder sb = new StringBuilder();
        for (String s : pickedDefs) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        prefs.edit().putString("picked_defs", sb.toString()).apply();
    }

    /**
     * Запускает полный опрос машины. Занимает очередь обмена на несколько секунд (адресов
     * несколько сотен, и каждый читается дважды), поэтому приборы на это время замирают — об этом
     * честно сказано в диалоге, иначе человек решит, что программа повисла.
     */
    private void startCarScan() {
        if (lastScan != null) {
            showCarScan(lastScan);
            return;
        }
        if (demoNow) {
            // В демо-режиме показания выдумывает сама программа, и справочник проверять не на чем.
            ActLog.act("проверка машины не запущена: включён демо-режим");
            new AlertDialog.Builder(this)
                    .setTitle("Сейчас демо-режим")
                    .setMessage("Показания в демо-режиме программа выдумывает сама, поэтому "
                            + "проверять по справочнику нечего.\n\nНажмите точку состояния наверху "
                            + "и выберите подключение по USB, дождитесь «Подключено: OpenPort 2.0, "
                            + "Subaru (ROM …)» — и запускайте проверку.")
                    .setPositiveButton("Выбрать подключение", (d, w) -> showBtPicker())
                    .setNegativeButton("Позже", null)
                    .show();
            return;
        }
        if (session == null || !session.isConnected()) {
            toast("Нет связи с машиной — включите зажигание и дождитесь подключения");
            return;
        }
        ActLog.tap("меню «⋮» → Что отдаёт машина (полный справочник)");
        scanWait = new AlertDialog.Builder(this)
                .setTitle("Опрашиваю машину")
                .setMessage("Читаю весь справочник: несколько сотен адресов, каждый по два раза — "
                        + "иначе не отличить «параметра нет» от «параметр пока стоит».\n\n"
                        + "Займёт секунд десять-двадцать, приборы на это время замрут. Это нормально.")
                .setCancelable(false)
                .show();
        session.requestScan(rom -> SsmDefs.load(this, rom));
    }

    @Override
    public void onScan(final SsmScan scan, final String error) {
        runOnUiThread(() -> {
            if (scanWait != null) {
                try {
                    scanWait.dismiss();
                } catch (Exception ignored) {
                }
                scanWait = null;
            }
            if (scan == null) {
                ActLog.act("проверка машины не удалась: " + error);
                new AlertDialog.Builder(this)
                        .setTitle("Проверка не прошла")
                        .setMessage(error != null ? error : "машина не ответила")
                        .setPositiveButton("Понятно", null)
                        .show();
                return;
            }
            lastScan = scan;
            ActLog.act("проверка машины: " + scan.summary());
            logScan(scan);
            showCarScan(scan);
        });
    }

    /** Весь результат — в журнал действий, чтобы его можно было забрать с флешки и разобрать. */
    private void logScan(SsmScan s) {
        ActLog.add("===== СПРАВОЧНИК МАШИНЫ =====");
        ActLog.add("  ROM " + s.romId + ", источник: " + s.source);
        ActLog.add("  " + s.summary());
        logScanGroup("ПАРАМЕТРЫ", s.params);
        logScanGroup("ПЕРЕКЛЮЧАТЕЛИ", s.switches);
        logScanGroup("РАСШИРЕННЫЕ (по этой прошивке)", s.extended);
        mirrorActLog();
    }

    private void logScanGroup(String title, List<SsmScan.Row> rows) {
        ActLog.add("  --- " + title + " ---");
        for (SsmScan.Row r : rows) {
            if (r.status == SsmScan.ABSENT) continue;
            ActLog.add("  " + r.id + " " + r.name + ": " + r.statusText()
                    + (Double.isNaN(r.value) ? (r.isSwitch ? (r.on ? " (включён)" : " (выключен)") : "")
                    : " = " + String.format(Locale.US, "%." + r.dec + "f", r.value) + " " + r.unit));
        }
        // чего у машины нет — одной строкой, чтобы не раздувать журнал на сотню строк
        StringBuilder absent = new StringBuilder();
        for (SsmScan.Row r : rows) {
            if (r.status != SsmScan.ABSENT) continue;
            if (absent.length() > 0) absent.append(", ");
            absent.append(r.id);
        }
        if (absent.length() > 0) ActLog.add("  нет у этой машины: " + absent);
    }

    private static int scanColor(int status) {
        switch (status) {
            case SsmScan.DATA:
                return 0xFF7BD88F;
            case SsmScan.IDLE:
                return 0xFFFFB84D;
            case SsmScan.SILENT:
                return 0xFFFF6B6B;
            default:
                return 0xFF5E6872;
        }
    }

    /** Три вкладки — ровно по трём разным природам записей: числа, биты и привязанные к прошивке. */
    private void showCarScan(final SsmScan s) {
        final int[] tab = {0};
        final boolean[] onlyLive = {true};
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(10));

        final LinearLayout tabs = new LinearLayout(this);
        final TextView t0 = auditTab("Параметры");
        final TextView t1 = auditTab("Переключатели");
        final TextView t2 = auditTab("Расширенные");
        tabs.addView(t0);
        tabs.addView(t1);
        tabs.addView(t2);
        box.addView(tabs);

        final TextView head = new TextView(this);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        head.setTextColor(0xFF93A0AC);
        head.setPadding(0, dp(8), 0, dp(6));
        box.addView(head);

        final TextView filter = new TextView(this);
        filter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        filter.setTextColor(0xFF6FA8DC);
        filter.setPadding(0, 0, 0, dp(6));
        box.addView(filter);

        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView sc = new ScrollView(this);
        sc.addView(list);
        box.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(320)));

        final Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            List<SsmScan.Row> rows = tab[0] == 0 ? s.params : tab[0] == 1 ? s.switches : s.extended;
            t0.setAlpha(tab[0] == 0 ? 1f : 0.5f);
            t1.setAlpha(tab[0] == 1 ? 1f : 0.5f);
            t2.setAlpha(tab[0] == 2 ? 1f : 0.5f);
            head.setText("ROM " + s.romId + " · идут данные " + s.count(rows, SsmScan.DATA)
                    + " · есть, но стоят " + s.count(rows, SsmScan.IDLE)
                    + " · не отвечают " + s.count(rows, SsmScan.SILENT)
                    + " · нет у машины " + s.count(rows, SsmScan.ABSENT)
                    + (tab[0] == 2 ? "\nРасширенные читаются из памяти ЭБУ и привязаны к вашей прошивке."
                    : "\nГалочка — взять в рабочий набор. Вывод на приборы и плитки — следующей сборкой."));
            filter.setText(onlyLive[0] ? "Показаны только доступные — нажмите, чтобы увидеть все"
                    : "Показаны все, включая отсутствующие — нажмите, чтобы скрыть их");
            list.removeAllViews();
            int shown = 0;
            for (SsmScan.Row r : rows) {
                if (onlyLive[0] && r.status == SsmScan.ABSENT) continue;
                list.addView(scanRow(r, fill[0]));
                shown++;
            }
            if (shown == 0) {
                TextView empty = new TextView(this);
                empty.setText(tab[0] == 2
                        ? "Для прошивки " + s.romId + " расширенных параметров в справочнике нет. "
                        + "Пришлите журнал — добавлю определение под эту прошивку."
                        : "Пусто");
                empty.setTextColor(0xFF93A0AC);
                empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                empty.setPadding(0, dp(10), 0, dp(10));
                list.addView(empty);
            }
        };
        t0.setOnClickListener(v -> {
            tab[0] = 0;
            fill[0].run();
        });
        t1.setOnClickListener(v -> {
            tab[0] = 1;
            fill[0].run();
        });
        t2.setOnClickListener(v -> {
            tab[0] = 2;
            fill[0].run();
        });
        filter.setOnClickListener(v -> {
            onlyLive[0] = !onlyLive[0];
            fill[0].run();
        });
        fill[0].run();

        new AlertDialog.Builder(this)
                .setTitle("Что отдаёт машина")
                .setView(box)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Опросить заново", (d, w) -> {
                    lastScan = null;
                    startCarScan();
                })
                .show();
    }

    private View scanRow(final SsmScan.Row r, final Runnable after) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        TextView dot = new TextView(this);
        dot.setText("●");
        dot.setTextColor(scanColor(r.status));
        dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        dot.setPadding(0, 0, dp(8), 0);
        row.addView(dot);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(this);
        name.setText(r.name);
        name.setTextColor(r.status == SsmScan.ABSENT ? 0xFF6B757E : 0xFFE6EDF3);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        texts.addView(name);
        TextView sub = new TextView(this);
        String val = r.isSwitch ? (r.on ? "включён" : "выключен")
                : Double.isNaN(r.value) ? "—"
                : String.format(Locale.US, "%." + r.dec + "f", r.value) + (r.unit.isEmpty() ? "" : " " + r.unit);
        sub.setText(r.id + " · " + r.statusText() + (r.status == SsmScan.ABSENT ? "" : " · " + val));
        sub.setTextColor(0xFF8A96A2);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        texts.addView(sub);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (r.usable()) {
            final TextView mark = new TextView(this);
            mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            mark.setPadding(dp(10), dp(2), dp(4), dp(2));
            mark.setText(pickedDefs.contains(r.id) ? "☑" : "☐");
            mark.setTextColor(pickedDefs.contains(r.id) ? 0xFF7BD88F : 0xFF7C8894);
            mark.setOnClickListener(v -> {
                if (pickedDefs.contains(r.id)) pickedDefs.remove(r.id);
                else pickedDefs.add(r.id);
                savePickedDefs();
                ActLog.set("рабочий набор, " + r.name, pickedDefs.contains(r.id) ? "нет" : "есть",
                        pickedDefs.contains(r.id) ? "есть" : "нет");
                after.run();
            });
            row.addView(mark);
        }
        if (!r.about.isEmpty()) {
            row.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle(r.name)
                    .setMessage(r.about)
                    .setPositiveButton("Понятно", null)
                    .show());
        }
        return row;
    }

    private TextView auditTab(String title) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setAllCaps(true);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        t.setTextColor(0xFFE6EDF3);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF161D24);
        bg.setStroke(dp(1), 0xFF2A323A);
        bg.setCornerRadius(dp(8));
        t.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(8), 0);
        t.setLayoutParams(lp);
        return t;
    }

    private View auditRow(final Params.P q, String st, Double value, final Runnable after) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, dp(5));

        final TextView check = new TextView(this);
        boolean on = workParams.contains(q.id);
        check.setText(on ? "☑" : "☐");
        check.setTextColor(on ? 0xFF3DD68C : 0xFF6B7682);
        check.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        check.setWidth(dp(30));
        check.setOnClickListener(v -> {
            if (workParams.contains(q.id)) workParams.remove(q.id);
            else workParams.add(q.id);
            saveWorkParams();
            ActLog.set("рабочий параметр «" + q.name + "»",
                    workParams.contains(q.id) ? "нет" : "да",
                    workParams.contains(q.id) ? "да" : "нет");
            if (after != null) after.run();
        });
        row.addView(check);

        TextView mark = new TextView(this);
        mark.setText(st.startsWith("идёт") ? "▶" : st.startsWith("нет") ? "·" : "○");
        mark.setTextColor(statusColor(st));
        mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mark.setWidth(dp(20));
        row.addView(mark);

        TextView name = new TextView(this);
        name.setText(q.name);
        name.setTextColor(0xFFE6EDF3);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        name.setMaxLines(1);
        row.addView(name, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView val = new TextView(this);
        val.setText(value == null ? "—"
                : String.format(Locale.US, "%." + q.dec + "f", value) + (q.unit.isEmpty() ? "" : " " + q.unit));
        val.setTextColor(0xFFFFFFFF);
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        val.setGravity(Gravity.END);
        row.addView(val, new LinearLayout.LayoutParams(dp(96),
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView status = new TextView(this);
        status.setText(st);
        status.setTextColor(statusColor(st));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setGravity(Gravity.END);
        row.addView(status, new LinearLayout.LayoutParams(dp(118),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /**
     * Выбор темы панели. Тема меняет фон, нижние плитки, вставки и кнопки — но не три круглых
     * прибора: у них свой стиль шкалы и свой цвет подсветки, они остаются как настроены.
     */
    private void pickPanelTheme() {
        final String[] names = PanelTheme.names();
        new AlertDialog.Builder(this)
                .setTitle("Тема панели")
                .setSingleChoiceItems(names, panelThemeIndex, (d, which) -> {
                    ActLog.set("тема панели", pt().name, names[which]);
                    panelThemeIndex = which;
                    panelBgLayer = pt().layer;
                    panelBgColor = PANEL_BG_DEFAULT;
                    prefs.edit()
                            .putInt("panel_theme", panelThemeIndex)
                            .putInt("panel_bg_layer", panelBgLayer)
                            .putInt("panel_bg_color", panelBgColor)
                            .apply();
                    applyPanelTheme();
                    d.dismiss();
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    /** Перекрашивает всё, что зависит от темы: фон, плитки, вставки и кнопки верхней строки. */
    private void applyPanelTheme() {
        applyPanelBackground();
        buildTiles(lastLink);
        for (int i = 0; i < gapTile.length; i++) refreshGapTile(i);
        restyleBar(top);
        if (collapseHandle != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(pt().faceTop);
            bg.setStroke(dp(1), pt().tileRim);
            bg.setCornerRadius(dp(8));
            collapseHandle.setBackground(bg);
            collapseHandle.setTextColor(pt().btnText);
        }
        refreshDepthToggle();
        ActLog.act("тема панели применена: " + pt().name);
    }

    /** Перекрашивает кнопки верхней строки, не пересобирая её: обходит дерево и меняет фон. */
    private void restyleBar(View v) {
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) restyleBar(g.getChildAt(i));
            return;
        }
        if (!(v instanceof TextView)) return;
        if (v == miniDot || v == status) return;
        if (!(v.getBackground() instanceof GradientDrawable)) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pt().btnFill);
        bg.setStroke(dp(1), pt().btnStroke);
        bg.setCornerRadius(dp(6));
        v.setBackground(bg);
        ((TextView) v).setTextColor(pt().btnText);
    }

    /** Внешняя "подсветка вокруг прибора" (ореол за ободком) — отдельно от цвета подсветки и дизайна панели. */
    private void toggleOuterGlow() {
        NeedleGauge.outerGlow = !NeedleGauge.outerGlow;
        prefs.edit().putBoolean("outer_glow", NeedleGauge.outerGlow).apply();
        for (NeedleGauge g : dial) g.invalidate();
        toast(NeedleGauge.outerGlow ? "Подсветка вокруг прибора включена" : "Подсветка вокруг прибора выключена");
    }

    /**
     * Текущая неисправность или след в памяти. ЭБУ держит два набора бит: «сейчас» — то, что
     * видно прямо в эту секунду, и «в памяти» — то, что было когда-то и стирается самим блоком
     * через несколько циклов прогрева. На экран полосой выносим только текущие: код из памяти
     * ездить не мешает, и держать из-за него предупреждение перед глазами незачем.
     */
    private static boolean isCurrentFault(String s) {
        return s.contains("(сейчас");
    }

    /** Код без описания — «P0420» из «P0420 — … (в памяти)». Признание храним по коду. */
    private static String faultKey(String s) {
        int i = s.indexOf(" — ");
        return i > 0 ? s.substring(0, i) : s;
    }

    private void loadFaultsSeen() {
        faultsSeen.clear();
        String saved = prefs.getString("faults_seen", "");
        for (String t : saved.split("\n")) if (!t.trim().isEmpty()) faultsSeen.add(t.trim());
    }

    private void saveFaultsSeen() {
        StringBuilder sb = new StringBuilder();
        for (String k : faultsSeen) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(k);
        }
        prefs.edit().putString("faults_seen", sb.toString()).apply();
    }

    /** Признать показанные коды: полоса уходит и по ним больше не поднимается. */
    private void acknowledgeFaults(String why) {
        for (String c : faults) faultsSeen.add(faultKey(c));
        saveFaultsSeen();
        blinkUntil = 0;
        handler.removeCallbacks(blinker);
        faultBanner.setAlpha(1f);
        faultBanner.setVisibility(View.GONE);
        stopSignal();
        ActLog.act("полоса неисправности скрыта (" + why + "), признаны коды: " + faultsSeen);
    }

    /** Снять признание со всех кодов: полоса снова поднимется по текущим неисправностям. */
    private void forgetSeenFaults() {
        if (faultsSeen.isEmpty()) {
            toast("Скрытых кодов нет");
            return;
        }
        int n = faultsSeen.size();
        ActLog.act("снято признание с кодов: " + faultsSeen);
        faultsSeen.clear();
        saveFaultsSeen();
        toast("Снял признание с " + n + " — полоса поднимется снова, если код горит сейчас");
    }

    private void toggleAutoDtc() {
        boolean on = !prefs.getBoolean("dtc_auto", true);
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
            boolean had = !faults.isEmpty();
            faults = new ArrayList<>(codes);
            if (codes.isEmpty()) {
                if (had) ActLog.state("ошибок больше нет — полоса убрана");
                faultBanner.setVisibility(View.GONE);
                return;
            }

            // Признание действует на один случай. Как только ЭБУ перестал сообщать код как
            // текущий — после сброса или потому что неисправность ушла, — признание снимается.
            // Иначе живая неисправность, однажды скрытая, молчала бы навсегда.
            Set<String> currentNow = new HashSet<>();
            for (String c : codes) if (isCurrentFault(c)) currentNow.add(faultKey(c));
            if (faultsSeen.retainAll(currentNow)) {
                saveFaultsSeen();
                ActLog.act("признание снято с кодов, которых больше нет среди текущих");
            }

            // полосой тревожим только текущими кодами и только теми, что ещё не признаны
            List<String> alarm = new ArrayList<>();
            int memOnly = 0;
            for (String c : codes) {
                if (!isCurrentFault(c)) {
                    memOnly++;
                    continue;
                }
                if (!faultsSeen.contains(faultKey(c))) alarm.add(c);
            }
            if (alarm.isEmpty()) {
                if (faultBanner.getVisibility() == View.VISIBLE) {
                    blinkUntil = 0;
                    faultBanner.setAlpha(1f);
                    faultBanner.setVisibility(View.GONE);
                }
                if (had != !codes.isEmpty() || memOnly > 0) {
                    ActLog.state("коды есть, но тревожить нечем: "
                            + "в памяти " + memOnly + ", признано " + (codes.size() - memOnly - alarm.size())
                            + " — полосы нет");
                }
                return;
            }

            boolean fresh = faultBanner.getVisibility() != View.VISIBLE;
            String first = alarm.get(0);
            faultBanner.setText("⚠ НЕИСПРАВНОСТЬ: " + first
                    + (alarm.size() > 1 ? "   · и ещё " + (alarm.size() - 1) + " — нажмите, чтобы прочитать" : ""));
            faultBanner.setVisibility(View.VISIBLE);
            if (fresh) {
                LOG.add("НЕИСПРАВНОСТИ: " + codes);
                ActLog.state("НЕИСПРАВНОСТЬ от ЭБУ, текущих " + alarm.size()
                        + ", в памяти " + memOnly + ": " + alarm
                        + " — оранжевая полоса, мигание 20 с, сигнал ≈5 с");
                blinkUntil = System.currentTimeMillis() + 20000;
                handler.removeCallbacks(blinker);
                handler.post(blinker);
                // тот же механизм, что у предупреждений по параметрам: не один писк, а ≈5 с
                alarmSoundId = -1;
                logAudioLevels("тревога по неисправности");
                playSignal(faultVoice(), 100);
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
        name.setTextColor(pt().label);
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
        t.value.setTextColor(pt().value);
        t.value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        t.value.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        t.value.setMaxLines(1);
        t.value.setIncludeFontPadding(false);
        // мягкое свечение цифр в цвет подсветки
        t.value.setShadowLayer(dp(9), 0, 0, (NeedleGauge.accent & 0x00FFFFFF) | 0xB0000000);
        row.addView(t.value);
        t.unit = new TextView(this);
        t.unit.setText(unit);
        t.unit.setTextColor(pt().unit);
        t.unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.unit.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        t.unit.setPadding(dp(5), 0, 0, 0);
        t.unit.setMaxLines(1);
        row.addView(t.unit);
        t.box.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return t;
    }

    /**
     * Составная плитка «Пик наддув»: давление наддува и обороты в момент пика, рядом,
     * разделённые тонкой чертой, плюс значок сброса (долгое нажатие).
     */
    private Tile makePeakBoostTile() {
        Tile t = new Tile();
        t.decimals = 2;
        t.box = new LinearLayout(this);
        t.box.setOrientation(LinearLayout.VERTICAL);
        t.box.setGravity(Gravity.CENTER);
        t.box.setBackground(tileBackground());
        t.box.setPadding(dp(6), dp(2), dp(6), dp(4));

        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(this);
        name.setText("ПИК НАДДУВ");
        name.setAllCaps(true);
        name.setLetterSpacing(0.06f);
        name.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        name.setTextColor(pt().label);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(1);
        headRow.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView reset = new TextView(this);
        reset.setText("⟲");
        reset.setTextColor(pt().unit);
        reset.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        reset.setPadding(dp(8), 0, dp(2), 0);
        reset.setOnLongClickListener(v -> {
            resetPeakBoost();
            toast("Пик наддува сброшен");
            return true;
        });
        headRow.addView(reset, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        t.box.addView(headRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);

        t.value = new TextView(this);
        t.value.setText("– –");
        t.value.setTextColor(pt().value);
        t.value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 25);
        t.value.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        t.value.setMaxLines(1);
        t.value.setIncludeFontPadding(false);
        t.value.setShadowLayer(dp(9), 0, 0, (NeedleGauge.accent & 0x00FFFFFF) | 0xB0000000);
        row.addView(t.value);
        t.unit = new TextView(this);
        t.unit.setText("бар");
        t.unit.setTextColor(pt().unit);
        t.unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.unit.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        t.unit.setPadding(dp(4), 0, dp(8), 0);
        t.unit.setMaxLines(1);
        row.addView(t.unit);

        View divider = new View(this);
        divider.setBackgroundColor(0xFF3A4249);
        row.addView(divider, new LinearLayout.LayoutParams(dp(1), dp(22)));

        t.value2 = new TextView(this);
        t.value2.setText("– –");
        t.value2.setTextColor(0xFFCBD3DA);
        t.value2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        t.value2.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        t.value2.setMaxLines(1);
        t.value2.setPadding(dp(8), 0, dp(2), 0);
        row.addView(t.value2);
        TextView unit2 = new TextView(this);
        unit2.setText("об/мин");
        unit2.setTextColor(pt().unit);
        unit2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        unit2.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        unit2.setPadding(dp(3), 0, 0, 0);
        unit2.setMaxLines(1);
        row.addView(unit2);

        t.box.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return t;
    }

    /** Обновляет составную плитку «Пик наддув» текущими запомненными значениями (если она сейчас на экране). */
    private void updatePeakBoostDisplay() {
        for (Tile t : tiles) if (t.id == Ids.PEAK_BOOST) updatePeakBoostTile(t);
    }

    private void updatePeakBoostTile(Tile t) {
        t.value.setText(Double.isNaN(peakBoostBar) ? "– –" : String.format(Locale.US, "%.2f", peakBoostBar));
        if (t.value2 != null) {
            t.value2.setText(Double.isNaN(peakBoostRpm) ? "– –" : String.format(Locale.US, "%.0f", peakBoostRpm));
        }
    }

    /** Сбрасывает запомненный пик наддува — вручную (долгое нажатие) или автоматически при подключении. */
    private void resetPeakBoost() {
        peakBoostBar = Double.NaN;
        peakBoostRpm = Double.NaN;
        updatePeakBoostDisplay();
    }

    // ---------- жизненный цикл и сессия ----------

    @Override
    protected void onStart() {
        super.onStart();
        ActLog.state("приложение на экране");
        handler.removeCallbacks(actPulse);
        handler.postDelayed(actPulse, 60000);
        if (graphMode) handler.post(graphTick);
        String mode = mode();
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
                demoNow = false;
                prefs.edit().putString("mode", "usb").apply();
                startSession();
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ActLog.state("приложение закрыто");
        mirrorActLog();
        handler.removeCallbacks(actPulse);
        horn.stop();
        if (recording) stopRecording();
    }

    @Override
    protected void onStop() {
        super.onStop();
        ActLog.state("приложение свёрнуто (ушло с экрана)");
        mirrorActLog();
        handler.removeCallbacks(graphTick);
        handler.removeCallbacks(actPulse);
        if (recording) stopRecording();
        stopSession();
    }

    private void stopSession() {
        if (session != null) {
            ActLog.state("связь закрыта");
            session.shutdown();
            session = null;
        }
    }

    /** Нажатие на зелёную точку статуса: если подключено — отключаем, если нет — открываем выбор адаптера. */
    private void onStatusTap() {
        boolean conn = session != null && session.isConnected();
        ActLog.tap("точка статуса (сейчас " + (conn ? "подключено" : "не подключено") + ")");
        if (conn) {
            stopSession();
            status.setText("●  Отключено");
            status.setTextColor(MUTED);
            miniDot.setTextColor(MUTED);
            for (NeedleGauge g : dial) {
                g.clear();
                g.setAlarm(false);
            }
            for (Tile t : tiles) {
                t.value.setText("– –");
                t.alarm = false;
                t.value.setTextColor(pt().value);
                t.box.setBackground(tileBackground());
            }
            toast("Отключено");
        } else {
            showConnectionDialog();
        }
    }

    /**
     * Демо-режим включён <b>только на этот запуск</b>. Он нужен, чтобы настраивать вид приборов,
     * слушать сигналы и проверять экраны дома, без машины; но раньше он сохранялся как обычный
     * способ подключения и оставался включённым хоть неделю, а показания при этом выдумывает сама
     * программа. На тесте так и вышло: цифры бежали, а машина была ни при чём. Поэтому выбор
     * «демо» не пишется в настройки: закрыли программу — вернулось настоящее подключение.
     */
    private boolean demoNow;

    /** Способ подключения, с учётом разового демо-режима. */
    private String mode() {
        return demoNow ? "demo" : prefs.getString("mode", "");
    }

    private void startSession() {
        stopSession();
        String mode = mode();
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
        ActLog.state("старт подключения, режим " + mode);
        session = new ObdSession(this::createLinks, this);
        session.start();
    }

    /** Вызывается из фонового потока: какие способы связи пробовать по порядку. */
    private List<CarLink> createLinks() throws Exception {
        List<CarLink> list = new ArrayList<>();
        String mode = mode();
        if (mode.equals("usb")) {
            final Context app = getApplicationContext();
            list.add(new SsmLink(() -> UsbCdcPort.open(app), new DtcTable(app), LOG, new SsmLink.Baro() {
                @Override
                public double get() {
                    return prefs.getFloat("baro_kpa", Float.NaN);
                }

                @Override
                public void put(double kpa) {
                    prefs.edit().putFloat("baro_kpa", (float) kpa).apply();
                }
            }));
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
            ActLog.state((connected ? "подключено — " : "не подключено — ") + text);
            status.setText(connected ? "●  Подключено" : "●  " + text);
            status.setTextColor(connected ? 0xFF7BD88F : MUTED);
            miniDot.setTextColor(connected ? 0xFF7BD88F : MUTED);
            if (!connected) {
                for (NeedleGauge g : dial) {
                    g.clear();
                    g.setAlarm(false);
                }
                lastValues.clear();
                limits.clearActive();
                alarmAt.clear();
        dismissed.clear();
                alarmValue.clear();
                refreshAlarms(false);
                for (Tile t : tiles) {
                    t.value.setText("– –");
                    t.alarm = false;
                    t.value.setTextColor(pt().value);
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
            // новое подключение/запуск двигателя — пик наддува сбрасывается автоматически
            resetPeakBoost();
            bindGraphs();
            s.setAutoDtc(prefs.getBoolean("dtc_auto", true));
        });
    }

    @Override
    public void onValue(final int id, final double value, final String unitHint) {
        final ObdSession s = (ObdSession) Thread.currentThread();
        runOnUiThread(() -> {
            if (!isCurrent(s)) return;
            valuesThisMinute++;
            lastValues.put(id, value);
            lastSeenAt.put(id, System.currentTimeMillis());
            Integer c = seenCount.get(id);
            seenCount.put(id, c == null ? 1 : c + 1);
            noteEngineState();
            // пик наддува копим только на заведённом двигателе: на стоянке по этому адресу
            // приходит атмосфера, и пик залипал бы на 0.00 ещё до первой поездки
            if (id == Ids.BOOST && engineRunning() && (Double.isNaN(peakBoostBar) || value > peakBoostBar)) {
                peakBoostBar = value;
                Double rpm = lastValues.get(Ids.RPM);
                peakBoostRpm = rpm != null ? rpm : Double.NaN;
                updatePeakBoostDisplay();
            }
            boolean firstPoint = history.get(id) == null;
            history.add(id, System.currentTimeMillis(), value);
            if (firstPoint) bindGraphs();
            // расход «сейчас» меняет единицы на ходу, а передача — не величина: порогов у них нет
            if (id != Ids.FUEL_NOW && id != Ids.GEAR) {
                int change = limits.update(id, value);
                if (change > 0) {
                    // запоминаем момент и значение срабатывания: по ним держим полосу и пульсацию
                    alarmAt.put(id, System.currentTimeMillis());
                    alarmValue.put(id, value);
                    // новый выход за порог — значит эпизод новый, прежнее «понял» больше не в счёт
                    dismissed.remove(id);
                } else if (limits.isActive(id)) {
                    // отсчёт удержания ведём от последнего мгновения за порогом, а не от первого:
                    // иначе после долгого передува пульсация гасла сразу, едва показание вернулось
                    alarmAt.put(id, System.currentTimeMillis());
                    // пока порог превышен, в полосе показываем самое «выдающееся» значение
                    Double was = alarmValue.get(id);
                    boolean over = !Float.isNaN(limits.hi(id)) && value >= limits.hi(id);
                    if (was == null || (over ? value > was : value < was)) alarmValue.put(id, value);
                }
                if (change != 0) refreshAlarms(change > 0 && limits.sound(id), id);
                else if (limits.isActive(id)) updateBanner();
            }
            show(id, value, unitHint);
        });
    }

    /** Двигатель крутится? По оборотам: они приходят в каждом пакете, отдельного признака нет. */
    private boolean engineRunning() {
        Double rpm = lastValues.get(Ids.RPM);
        return rpm != null && rpm >= ENGINE_RUNNING_RPM;
    }

    /**
     * Показания, которых при незаведённом двигателе не существует: блок управления отдаёт по ним
     * не ноль, а заглушку прошлого цикла (смесь так и держит 14.7, наддув — атмосферу). Рисовать
     * такое числом нельзя, это выдумка. Стрелка по ним стоит в начале шкалы, в окне «– –».
     */
    private static boolean engineOnly(int id) {
        return id == Ids.AFR || id == Ids.BOOST || id == Ids.LOAD || id == Ids.TIMING
                || id == Ids.MAF || id == Ids.FUEL_NOW || id == Ids.INJ_DUTY || id == Ids.KNOCK;
    }

    /** Ставит стрелку в начало шкалы, а в окно и плитки — прочерк. */
    private void blank(int id) {
        for (int i = 0; i < dial.length; i++) if (dialId[i] == id) dial[i].clear();
        for (int i = 0; i < gapIds.length; i++) {
            if (gapIds[i] == id && gapTile[i] != null) gapTile[i].value.setText("– –");
        }
        for (Tile t : tiles) if (t.id == id) t.value.setText("– –");
    }

    /** Выводит значение на прибор и/или плитку, где этот параметр сейчас показан. */
    private void show(int id, double value, String unitHint) {
        if (engineOnly(id) && !engineRunning()) {
            if (blanked.add(id)) blank(id);
            return;
        }
        blanked.remove(id);
        boolean alarm = pulseActive(id);
        for (int i = 0; i < dial.length; i++) {
            if (dialId[i] != id) continue;
            dial[i].setValue((float) value);
            dial[i].setAlarmPulse(limits.pulse(id));
            dial[i].setAlarm(alarm);
        }
        for (int i = 0; i < gapIds.length; i++) {
            if (gapIds[i] == id && gapTile[i] != null) {
                gapTile[i].value.setText(String.format(Locale.US, "%." + gapTile[i].decimals + "f", value));
            }
        }
        for (Tile t : tiles) {
            if (t.id != id) continue;
            showOnTile(t, id, value, unitHint, alarm);
        }
    }

    /** Та же плитка, но отдельным методом: параметр может стоять сразу на нескольких местах. */
    private void showOnTile(Tile t, int id, double value, String unitHint, boolean alarm) {
        t.value.setText(String.format(Locale.US, "%." + t.decimals + "f", value));
        if (unitHint != null) t.unit.setText(unitHint);
        if (t.alarm != alarm) {
            t.alarm = alarm;
            t.value.setTextColor(alarm ? 0xFFFF3B30 : 0xFFFFFFFF);
            t.box.setBackground(alarm ? alarmBackground() : tileBackground());
            if (alarm && limits.pulse(id)) {
                handler.removeCallbacks(alarmPulseTick);
                handler.post(alarmPulseTick);
            } else if (!alarm) {
                // возвращаем обычную подсветку цифр цветом подсветки приборов
                t.value.setShadowLayer(dp(9), 0, 0, (NeedleGauge.accent & 0x00FFFFFF) | 0xB0000000);
            }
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

    /**
     * Выбор сигналов прямо в программе: отдельно на предупреждение по параметру, отдельно на
     * неисправность. У каждого есть «прослушать», поэтому подбирать можно на магнитоле, в машине,
     * а не на словах.
     */
    private void pickSignals() {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(10));
        box.addView(sectionLabel("Предупреждение по параметру"));
        for (Beeper.Voice v : Beeper.WARN) box.addView(signalRow(v, true));
        box.addView(sectionLabel("Неисправность от ЭБУ"));
        for (Beeper.Voice v : Beeper.FAULT) box.addView(signalRow(v, false));

        ScrollView sc = new ScrollView(this);
        sc.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("Звуковые сигналы")
                .setView(sc)
                .setPositiveButton("Готово", (d, w) -> stopSignal())
                .setOnDismissListener(d -> stopSignal())
                .show();
    }

    /** Строка выбора: название, пояснение, кнопка «прослушать» и отметка выбранного. */
    private View signalRow(final Beeper.Voice v, final boolean forWarn) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(10), dp(9), dp(10), dp(9));

        final LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        final TextView mark = new TextView(this);
        mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        mark.setWidth(dp(26));
        head.addView(mark);

        TextView name = new TextView(this);
        name.setText(v.name);
        name.setTextColor(0xFFE6EDF3);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        name.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        head.addView(name, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView listen = new TextView(this);
        listen.setText("▶ прослушать");
        listen.setTextColor(NeedleGauge.accent);
        listen.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        listen.setPadding(dp(10), dp(6), dp(4), dp(6));
        listen.setOnClickListener(x -> {
            ActLog.tap("прослушать сигнал «" + v.name + "»");
            playSignal(v, 100);
        });
        head.addView(listen);
        row.addView(head);

        TextView about = new TextView(this);
        about.setText(v.about);
        about.setTextColor(0xFF93A0AC);
        about.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        about.setPadding(dp(26), 0, 0, 0);
        row.addView(about);

        final Runnable sync = () -> {
            boolean on = (forWarn ? warnVoice() : faultVoice()).id.equals(v.id);
            mark.setText(on ? "◉" : "○");
            mark.setTextColor(on ? 0xFF3DD68C : 0xFF6B7682);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(on ? 0xFF16221C : 0x00000000);
            bg.setStroke(dp(1), on ? 0xFF2E5C46 : 0x00000000);
            bg.setCornerRadius(dp(8));
            row.setBackground(bg);
        };
        sync.run();
        head.setOnClickListener(x -> {
            String was = (forWarn ? warnVoice() : faultVoice()).name;
            prefs.edit().putString(forWarn ? "snd_warn" : "snd_fault", v.id).apply();
            ActLog.set(forWarn ? "сигнал предупреждения" : "сигнал неисправности", was, v.name);
            // перекрашиваем все строки этой половины: выбранной может стать только одна
            ViewGroup parent = (ViewGroup) row.getParent();
            if (parent != null) {
                for (int i = 0; i < parent.getChildCount(); i++) {
                    View ch = parent.getChildAt(i);
                    Object tag = ch.getTag();
                    if (tag instanceof Runnable) ((Runnable) tag).run();
                }
            }
            playSignal(v, 100);
        });
        row.setTag(sync);
        return row;
    }

    /** Выбранный сигнал предупреждения по параметру. */
    private Beeper.Voice warnVoice() {
        return Beeper.warn(prefs.getString("snd_warn", "rough_hard"));
    }

    /** Выбранный сигнал неисправности. */
    private Beeper.Voice faultVoice() {
        return Beeper.fault(prefs.getString("snd_fault", "siren_hard"));
    }

    /**
     * Играет сигнал целиком, одним куском. Раньше звук собирался из отдельных писков по таймеру,
     * и это было источником двух ошибок подряд: то паузы не хватало и писки слипались, то тон
     * обрывал сам себя. Теперь вся последовательность считается заранее и отдаётся одним
     * буфером — рассыпаться ей негде.
     */
    private void playSignal(Beeper.Voice v, int volumePercent) {
        hornUntil = System.currentTimeMillis() + Beeper.lengthMs(v);
        horn.play(v, volumePercent);
    }

    private void stopSignal() {
        hornUntil = 0;
        horn.stop();
    }

    private boolean signalSounding() {
        return System.currentTimeMillis() < hornUntil;
    }

    /**
     * Пишет в журнал громкость каналов. Нужно, чтобы на жалобу «не слышу сигнал» можно было
     * ответить фактом: сигнал прозвучал, но канал стоял на нуле — или не прозвучал вовсе.
     */
    private void logAudioLevels(String why) {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            ActLog.add("ЗВУК (" + why + "): канал будильника "
                    + am.getStreamVolume(AudioManager.STREAM_ALARM) + " из "
                    + am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                    + ", канал музыки " + am.getStreamVolume(AudioManager.STREAM_MUSIC) + " из "
                    + am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        } catch (Exception e) {
            ActLog.err("чтение громкости", e);
        }
    }

    /**
     * Тап по сработавшему прибору или плитке убирает предупреждение целиком: звук, полосу
     * и пульсацию. Одного понимания достаточно — дальше полоса только закрывает приборы.
     * Вернётся предупреждение при следующем срабатывании, то есть когда показание придёт
     * в норму и выйдет за порог заново.
     */
    private void silenceAlarm(int id) {
        if (!pulseActive(id) && !bannerActive(id) && !signalSounding()) return;
        stopSignal();
        dismissed.add(id);
        updateBanner();
        handler.removeCallbacks(alarmPulseTick);
        handler.post(alarmPulseTick);
        ActLog.tap("тап по сработавшему «" + Params.get(id).name
                + "» — предупреждение убрано целиком до следующего срабатывания");
        toast("Понял — убрал. Напомню, если выйдет за порог снова");
    }

    private void updateBanner() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, Double> e : lastValues.entrySet()) {
            int id = e.getKey();
            if (!bannerActive(id)) continue;
            Object[] m = meta(id);
            float hi = limits.hi(id), lo = limits.lo(id);
            // показываем значение, на котором сработало: к этому моменту текущее уже может быть в норме
            Double peak = alarmValue.get(id);
            double v = peak != null ? peak : e.getValue();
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

    /** Пульсация прибора: порог превышен ИЛИ ещё не вышло время удержания (10 с от срабатывания). */
    private boolean pulseActive(int id) {
        // Предупреждение убрано тапом: звук и полоса молчат, но подмаргивание остаётся, пока
        // показание действительно за порогом. Так одно правило закрывает оба случая: короткий
        // передув к моменту тапа уже упал — мигание прекращается сразу; перегрев держится
        // минутами — прибор продолжает подмаргивать и гаснет сам, когда температура вернулась.
        if (dismissed.contains(id)) return limits.isActive(id);
        if (limits.isActive(id)) return true;
        Long at = alarmAt.get(id);
        return at != null && System.currentTimeMillis() - at < PULSE_HOLD_MS;
    }

    /** Полоса предупреждения сверху: порог превышен ИЛИ ещё не вышли 5 с от срабатывания. */
    private boolean bannerActive(int id) {
        if (dismissed.contains(id)) return false;
        if (limits.isActive(id)) return true;
        Long at = alarmAt.get(id);
        return at != null && System.currentTimeMillis() - at < BANNER_HOLD_MS;
    }

    private void refreshAlarms(boolean beepNow) {
        refreshAlarms(beepNow, -1);
    }

    /**
     * Пересобирает полосу предупреждения и звук; beepNow — только что сработал порог со звуком,
     * soundId — какой именно параметр сработал (у каждого своя громкость).
     */
    private void refreshAlarms(boolean beepNow, int soundId) {
        updateBanner();
        handler.removeCallbacks(alarmPulseTick);
        handler.post(alarmPulseTick);
        if (!limits.anyActive()) {
            muted = false;
            // сигнал и пульсацию здесь НЕ обрываем: они доигрывают своё время сами
            return;
        }
        if (beepNow && !muted) {
            alarmSoundId = soundId;
            int vol = soundId >= 0 ? limits.volume(soundId) : 100;
            Beeper.Voice v = warnVoice();
            logAudioLevels("тревога по параметру");
            ActLog.state("тревога «" + (soundId >= 0 ? Params.get(soundId).name : "?")
                    + "»: сигнал «" + v.name + "» на " + Beeper.lengthMs(v) / 1000.0
                    + " с, громкость " + vol + "%");
            playSignal(v, vol);
        }
    }

    /**
     * Пульсация плиток: приборы «дышат» сами, а плитки — обычные TextView, поэтому их подсветку
     * двигает один общий тик. Он сам останавливается, когда пульсировать уже нечему,
     * чтобы не грузить магнитолу впустую.
     */
    private String bannerSig = "";
    private final Runnable alarmPulseTick = new Runnable() {
        @Override
        public void run() {
            boolean any = false;
            float k = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() / 150.0);

            // приборы: тревога держится 10 с от срабатывания, даже если показание уже упало
            for (int i = 0; i < dial.length; i++) {
                boolean on = pulseActive(dialId[i]);
                dial[i].setAlarmPulse(limits.pulse(dialId[i]));
                dial[i].setAlarm(on);
                if (on) any = true;
            }

            // плитки: то же самое плюс «дыхание» подсветки цифр
            for (Tile t : tiles) {
                // галочку «пульсация» теперь слушается и плитка, а не только круглый прибор
                boolean on = pulseActive(t.id) && limits.pulse(t.id);
                if (t.alarm != on) {
                    t.alarm = on;
                    t.value.setTextColor(on ? 0xFFFF3B30 : 0xFFFFFFFF);
                    t.box.setBackground(on ? alarmBackground() : tileBackground());
                    if (!on) {
                        t.value.setShadowLayer(dp(9), 0, 0, (NeedleGauge.accent & 0x00FFFFFF) | 0xB0000000);
                    }
                }
                if (on) {
                    any = true;
                    if (limits.pulse(t.id)) {
                        t.value.setShadowLayer(dp(6) + dp(9) * k, 0, 0,
                                0xFFFF3B30 & 0x00FFFFFF | ((70 + (int) (185 * k)) << 24));
                    }
                }
            }

            // полоса сверху живёт своё время (5 с): перерисовываем её только когда состав изменился
            StringBuilder sig = new StringBuilder();
            for (Integer id : lastValues.keySet()) if (bannerActive(id)) sig.append(id).append(',');
            if (!sig.toString().equals(bannerSig)) {
                bannerSig = sig.toString();
                updateBanner();
            }
            if (any || sig.length() > 0 || signalSounding()) handler.postDelayed(this, 60);
        }
    };

    /** После изменения порогов: красные зоны приборов и состояние тревог пересчитываются. */
    private void limitsChanged() {
        for (int i = 0; i < dial.length; i++) {
            dial[i].setWarn(zoneOf(Params.get(dialId[i])));
            dial[i].setAlarmPulse(limits.pulse(dialId[i]));
            dial[i].setAlarm(false);
        }
        bindGraphs();
        handler.removeCallbacks(alarmPulseTick);
        alarmAt.clear();
        dismissed.clear();
        alarmValue.clear();
        bannerSig = "";
        for (Tile t : tiles) {
            t.alarm = false;
            t.value.setTextColor(pt().value);
            t.value.setShadowLayer(dp(9), 0, 0, (NeedleGauge.accent & 0x00FFFFFF) | 0xB0000000);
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
        hint.setText("Когда показание дойдёт до границы, прибор покраснеет и начнёт пульсировать, "
                + "сверху появится предупреждение и прозвучит сигнал на ≈6 секунд. Тап по сработавшему "
                + "прибору глушит звук, пульсация остаётся, пока показание не вернётся в норму. "
                + "Пустое поле — граница выключена."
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
        // ---- блок предупреждения: звук с громкостью и прослушиванием, отдельно пульсация ----
        View sep = new View(this);
        sep.setBackgroundColor(0xFF2A323A);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        sl.setMargins(0, dp(14), 0, dp(8));
        box.addView(sep, sl);

        final CheckBox snd = new CheckBox(this);
        snd.setText("🔊  Звук предупреждения");
        snd.setChecked(limits.sound(id));
        box.addView(snd);

        final TextView volLabel = new TextView(this);
        volLabel.setTextColor(0xFF8C959D);
        volLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        volLabel.setPadding(dp(34), dp(6), 0, 0);
        box.addView(volLabel);

        LinearLayout volRow = new LinearLayout(this);
        volRow.setOrientation(LinearLayout.HORIZONTAL);
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        volRow.setPadding(dp(30), 0, 0, 0);
        final SeekBar vol = new SeekBar(this);
        vol.setMax(100);
        vol.setProgress(limits.volume(id));
        volRow.addView(vol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView listen = new TextView(this);
        listen.setText("▶  Прослушать");
        listen.setTextColor(0xFFE6ECF2);
        listen.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        listen.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable lbg = new GradientDrawable();
        lbg.setColor(0xFF1A2027);
        lbg.setStroke(dp(1), 0xFF3A4249);
        lbg.setCornerRadius(dp(8));
        listen.setBackground(lbg);
        volRow.addView(listen, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(volRow);

        volLabel.setText("Громкость: " + vol.getProgress() + "%");
        vol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                volLabel.setText("Громкость: " + Math.max(1, progress) + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                // сразу даём послушать, что получилось, — не надо отдельно тянуться к кнопке
                playSignal(warnVoice(), Math.max(1, sb.getProgress()));
            }
        });
        listen.setOnClickListener(v -> {
            ActLog.tap("прослушать сигнал «" + m[1] + "» на " + Math.max(1, vol.getProgress()) + "%");
            playSignal(warnVoice(), Math.max(1, vol.getProgress()));
        });
        // ползунок и прослушивание имеют смысл только при включённом звуке
        final Runnable syncSound = () -> {
            boolean on = snd.isChecked();
            vol.setEnabled(on);
            listen.setEnabled(on);
            listen.setAlpha(on ? 1f : 0.4f);
            volLabel.setAlpha(on ? 1f : 0.4f);
        };
        syncSound.run();
        snd.setOnCheckedChangeListener((b, on) -> syncSound.run());

        final CheckBox pls = new CheckBox(this);
        pls.setText("💡  Подсветка с пульсацией прибора");
        pls.setChecked(limits.pulse(id));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pl.setMargins(0, dp(6), 0, 0);
        box.addView(pls, pl);
        TextView plsHint = new TextView(this);
        plsHint.setText("Прибор мигает красным ободком, пока показание за порогом — "
                + "видно боковым зрением, какой именно параметр сработал.");
        plsHint.setTextColor(0xFF7C8894);
        plsHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        plsHint.setPadding(dp(34), 0, 0, dp(4));
        box.addView(plsHint);

        android.widget.ScrollView boxScroll = new android.widget.ScrollView(this);
        boxScroll.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("Предупреждение: " + m[1])
                .setView(boxScroll)
                .setPositiveButton("Сохранить", (d, w) -> {
                    float h = parse(hi.getText().toString()), l = parse(lo.getText().toString());
                    if (!Float.isNaN(h) && !Float.isNaN(l) && l >= h) {
                        toast("Нижняя граница должна быть меньше верхней — не сохранено");
                        return;
                    }
                    ActLog.set("предупреждение «" + m[1] + "»",
                            "ниже " + limits.lo(id) + " / выше " + limits.hi(id)
                                    + ", звук " + limits.sound(id) + " (" + limits.volume(id) + "%)"
                                    + ", пульсация " + limits.pulse(id),
                            "ниже " + l + " / выше " + h
                                    + ", звук " + snd.isChecked() + " (" + Math.max(1, vol.getProgress()) + "%)"
                                    + ", пульсация " + pls.isChecked());
                    limits.set(id, h, l, snd.isChecked(), pls.isChecked(), Math.max(1, vol.getProgress()));
                    limitsChanged();
                })
                .setNeutralButton("По умолчанию", (d, w) -> {
                    ActLog.tap("порог «" + m[1] + "» — вернуть по умолчанию");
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
                    + (m[2].toString().isEmpty() ? "" : " " + m[2])
                    + (limits.sound(id) ? "  · 🔊 " + limits.volume(id) + "%" : "  · без звука")
                    + (limits.pulse(id) ? "  · пульсация" : "");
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

    /**
     * Список кодов двумя группами. Текущие — красным: это то, что ЭБУ видит прямо сейчас.
     * Хранящиеся в памяти — спокойным серо-жёлтым: они ездить не мешают и блок гасит их сам
     * через несколько циклов прогрева. Разделение важное: раньше и то и другое выглядело
     * одинаково тревожно.
     */
    private View dtcListView(List<String> codes) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int padH = dp(22), padV = dp(6);
        box.setPadding(padH, padV, padH, padV);

        List<String> cur = new ArrayList<>(), mem = new ArrayList<>();
        for (String c : codes) (isCurrentFault(c) ? cur : mem).add(c);

        if (!cur.isEmpty()) {
            box.addView(dtcHeader("Сейчас — ЭБУ видит неисправность", 0xFFFF5A5A));
            for (String c : cur) box.addView(dtcLine(c, 0xFFFF5A5A, true));
        }
        if (!mem.isEmpty()) {
            box.addView(dtcHeader("В памяти — было раньше, сейчас не горит", 0xFFD9A441));
            for (String c : mem) box.addView(dtcLine(c, 0xFFD9A441, false));
            TextView note = new TextView(this);
            note.setText("Эти коды блок управления гасит сам через несколько циклов прогрева. "
                    + "«Сбросить ЭБУ» стирает их сразу, но если неисправность осталась — код вернётся.");
            note.setTextColor(0xFF93A0AC);
            note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            note.setPadding(0, dp(8), 0, dp(2));
            box.addView(note);
        }
        if (codes.isEmpty()) box.addView(dtcHeader("Ошибок нет", 0xFF3DD68C));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        return scroll;
    }

    private TextView dtcHeader(String text, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setAllCaps(true);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        t.setLetterSpacing(0.06f);
        t.setPadding(0, dp(10), 0, dp(2));
        return t;
    }

    private TextView dtcLine(String code, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(code);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif-condensed", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setPadding(0, dp(5), 0, dp(5));
        return t;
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
            logDir = null;
            logDirForTree = null;
            mirroredBytes = -1;
            // сразу кладём туда журнал действий, чтобы файл появился не через минуту, а сейчас
            mirrorActLog();
            toast("Папка выбрана. Журнал этой прошивки — " + LOG_DIR_NAME + "/"
                    + ActLog.fileName() + ", обновляется там сам");
        }
    }

    /**
     * Если в «Ещё» выбрана папка для логов (например, флешка, вставленная в магнитолу) — кладёт
     * туда копию файла. Возвращает краткое описание места или null, если папка не выбрана
     * или сохранить не удалось (флешку вынули, права сброшены и т.п.) — тогда просто молча
     * остаётся обычное сохранение в «Загрузки».
     */
    /** Папка, которую приложение создаёт в выбранном месте, чтобы все журналы лежали вместе. */
    private static final String LOG_DIR_NAME = "ObdPanel";

    /** Найденная (или созданная) папка ObdPanel — чтобы не искать её при каждой записи. */
    private Uri logDir;
    private String logDirForTree;

    /**
     * Папка {@code ObdPanel} внутри выбранной: ищет её, а если нет — создаёт. Так на флешке не
     * свалка в корне, а одна папка со всеми файлами. Если провайдер не даёт создать папку (бывает
     * на магнитолах), работаем прямо в выбранной папке, как раньше.
     */
    private Uri logFolderDir() {
        String treeStr = prefs.getString("log_tree_uri", null);
        if (treeStr == null) return null;
        if (logDir != null && treeStr.equals(logDirForTree)) return logDir;
        Uri root = null;
        try {
            Uri tree = Uri.parse(treeStr);
            String rootId = android.provider.DocumentsContract.getTreeDocumentId(tree);
            root = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, rootId);
            Uri children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId);
            try (android.database.Cursor c = getContentResolver().query(children, new String[]{
                    android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    if (LOG_DIR_NAME.equals(c.getString(1))
                            && android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2))) {
                        logDir = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0));
                        logDirForTree = treeStr;
                        return logDir;
                    }
                }
            }
            Uri made = android.provider.DocumentsContract.createDocument(getContentResolver(), root,
                    android.provider.DocumentsContract.Document.MIME_TYPE_DIR, LOG_DIR_NAME);
            if (made != null) {
                logDir = made;
                logDirForTree = treeStr;
                return logDir;
            }
        } catch (Exception ignored) {
            // папку создать не дали — пишем в корень выбранной папки
        }
        logDir = root;
        logDirForTree = treeStr;
        return root;
    }

    /**
     * Ищет файл с таким именем в папке логов, чтобы перезаписать его, а не плодить копии
     * «имя (1)», «имя (2)» — журнал прошивки должен быть всегда одним файлом.
     */
    private Uri findInLogFolder(String name) {
        Uri dir = logFolderDir();
        if (dir == null) return null;
        try {
            Uri children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(dir,
                    android.provider.DocumentsContract.getDocumentId(dir));
            try (android.database.Cursor c = getContentResolver().query(children, new String[]{
                    android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    if (name.equals(c.getString(1))) {
                        return android.provider.DocumentsContract.buildDocumentUriUsingTree(dir, c.getString(0));
                    }
                }
            }
        } catch (Exception ignored) {
            // провайдер папки может не дать список — тогда просто создадим файл заново
        }
        return null;
    }

    /**
     * Держит на флешке свежую копию журнала действий. Сам журнал лежит внутри приложения
     * (Android/data/…), куда на новых Android файловым менеджером не попасть, поэтому если папка
     * на флешке выбрана — копия обновляется при запуске, раз в минуту и при уходе с экрана.
     * Так файл можно просто забрать с флешки, ничего не нажимая в приложении.
     */
    /**
     * Сколько символов журнала уже лежит в копии на флешке. Копия ДОПИСЫВАЕТСЯ, а не
     * перезаписывается целиком: при перезаписи файл сначала обнуляется, и если именно в этот момент
     * вытащить флешку или скопировать файл, он окажется пустым (так и получилось на тесте).
     * При дописывании файл только растёт, поэтому читающий всегда видит целый журнал.
     */
    private long mirroredBytes = -1;

    private void mirrorActLog() {
        if (prefs.getString("log_tree_uri", null) == null) return;
        try {
            byte[] all = ActLog.readAll().getBytes("UTF-8");
            Uri doc = findInLogFolder(ActLog.fileName());
            if (doc == null) {
                writeToLogFolder(ActLog.fileName(), "text/plain", all);
                mirroredBytes = all.length;
                return;
            }
            // После запуска приложения мы не знаем, сколько уже лежит на флешке. Раньше в этом
            // случае файл переписывался целиком — то есть сначала обнулялся, и копия, снятая
            // именно в этот момент, оказывалась пустой (так и выходило на тестах). Теперь просто
            // спрашиваем у флешки размер файла и продолжаем дописывать с этого места.
            if (mirroredBytes < 0) mirroredBytes = sizeInLogFolder(doc);
            if (mirroredBytes > all.length) {
                // журнал очистили или обрезали по размеру — только здесь переписываем целиком
                try (OutputStream os = getContentResolver().openOutputStream(doc, "wt")) {
                    if (os == null) return;
                    os.write(all);
                }
                mirroredBytes = all.length;
                return;
            }
            if (mirroredBytes == all.length) return;
            byte[] delta = Arrays.copyOfRange(all, (int) mirroredBytes, all.length);
            try (OutputStream os = getContentResolver().openOutputStream(doc, "wa")) {
                if (os == null) return;
                os.write(delta);
            }
            mirroredBytes = all.length;
        } catch (Exception e) {
            // провайдер папки может не поддерживать дописывание — тогда со следующего раза
            // пойдём по ветке полной перезаписи
            mirroredBytes = -1;
            ActLog.err("копия журнала на флешку", e);
        }
    }

    /** Размер файла в выбранной папке — чтобы продолжить дописывание, а не переписывать заново. */
    private long sizeInLogFolder(Uri doc) {
        try (android.database.Cursor c = getContentResolver().query(doc,
                new String[]{android.provider.DocumentsContract.Document.COLUMN_SIZE},
                null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
        }
        return 0;
    }

    private String writeToLogFolder(String name, String mime, byte[] bytes) {
        Uri dir = logFolderDir();
        if (dir == null) return null;
        try {
            Uri doc = android.provider.DocumentsContract.createDocument(getContentResolver(), dir, mime, name);
            if (doc == null) return null;
            try (OutputStream os = getContentResolver().openOutputStream(doc)) {
                if (os == null) return null;
                os.write(bytes);
            }
            return "флешка, папка " + LOG_DIR_NAME + ", файл " + name;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Убирает из папки на флешке журналы прошлых прошивок, оставляя файл текущей. Нужно потому,
     * что журнал каждой версии — отдельный файл, и со временем их набирается десяток: при разборе
     * важно, чтобы под руку не попался файл от старой сборки. Трогаем только журналы: записи
     * параметров (.csv) и журналы обмена остаются.
     */
    private void cleanOldLogsOnStick() {
        Uri dir = logFolderDir();
        if (dir == null) {
            toast("Папка на флешке не выбрана");
            return;
        }
        final List<Uri> doomed = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        try {
            Uri children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(dir,
                    android.provider.DocumentsContract.getDocumentId(dir));
            try (android.database.Cursor c = getContentResolver().query(children, new String[]{
                    android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    String n = c.getString(1);
                    if (n == null || n.equals(ActLog.fileName())) continue;
                    boolean journal = n.startsWith(ActLog.FILE_PREFIX) && n.endsWith(ActLog.FILE_SUFFIX);
                    boolean oldCopy = n.startsWith("obd-panel-actions") && n.endsWith(".txt");
                    if (!journal && !oldCopy) continue;
                    doomed.add(android.provider.DocumentsContract.buildDocumentUriUsingTree(dir, c.getString(0)));
                    names.add(n);
                }
            }
        } catch (Exception e) {
            ActLog.err("список журналов на флешке", e);
            toast("Не удалось прочитать папку на флешке");
            return;
        }
        if (doomed.isEmpty()) {
            toast("Лишних журналов нет — на флешке только " + ActLog.fileName());
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String n : names) sb.append("• ").append(n).append('\n');
        new AlertDialog.Builder(this)
                .setTitle("Убрать " + doomed.size() + " журнал(ов)?")
                .setMessage(sb + "\nОстанется журнал этой прошивки: " + ActLog.fileName())
                .setPositiveButton("Убрать", (d, w) -> {
                    int gone = 0;
                    for (Uri u : doomed) {
                        try {
                            if (android.provider.DocumentsContract.deleteDocument(getContentResolver(), u)) gone++;
                        } catch (Exception ignored) {
                        }
                    }
                    ActLog.tap("убраны журналы прошлых прошивок с флешки: " + gone + " из " + doomed.size());
                    toast("Убрано файлов: " + gone);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ---------- журнал и «О программе» ----------

    private byte[] textBytesOrEmpty(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Пишет текущий журнал обмена в «Загрузки»/папку приложения и, если выбрана, на флешку. Без диалога. */
    private String[] writeTraceLogNow(String extraHeader) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "obd-panel-" + BuildConfig.VERSION_NAME + "-obmen-" + stamp + ".txt";
        final String text = title() + ", " + Build.MANUFACTURER + " " + Build.MODEL + ", Android "
                + Build.VERSION.RELEASE + ", режим " + mode()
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

    /**
     * Журнал действий: пишется сам с запуска приложения и продолжается между запусками,
     * поэтому его достаточно один раз сохранить и прислать — в нём видна вся вечерняя подстройка.
     */
    private void showActLog() {
        final String text = ActLog.readAll();
        final boolean folder = prefs.getString("log_tree_uri", null) != null;

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        TextView where = new TextView(this);
        where.setTextColor(folder ? 0xFF7BD88F : 0xFFFFB84D);
        where.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        where.setPadding(dp(14), dp(10), dp(14), dp(4));
        where.setText(folder
                ? "Журнал этой прошивки обновляется на флешке сам: " + LOG_DIR_NAME + "/"
                + ActLog.fileName() + ". Один файл на одну прошивку — просто забрать с флешки, "
                + "ничего нажимать не нужно."
                : "Папка на флешке не выбрана, поэтому журнал лежит только внутри приложения, "
                + "куда файловым менеджером не попасть. Нажмите здесь, чтобы выбрать папку "
                + "на флешке — копия будет обновляться сама.");
        if (!folder) {
            where.setOnClickListener(v -> {
                ActLog.tap("журнал действий — выбрать папку на флешке");
                pickLogFolder();
            });
        }
        wrap.addView(where);

        TextView view = new TextView(this);
        view.setText(ActLog.tailText());
        view.setTextColor(0xFFD6DEE6);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        view.setTypeface(Typeface.MONOSPACE);
        int p = dp(12);
        view.setPadding(p, p, p, p);
        view.setTextIsSelectable(true);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(view);
        // открываем сразу на последних строках: интересно всегда то, что только что нажали
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        wrap.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        new AlertDialog.Builder(this)
                .setTitle("Журнал действий (" + (text.length() / 1024) + " КБ)")
                .setView(wrap)
                .setPositiveButton(folder ? "Обновить на флешке" : "Сохранить и отправить",
                        (d, w) -> saveActLog(text))
                .setNeutralButton("Очистить", (d, w) -> {
                    ActLog.clear();
                    ActLog.init(this, BuildConfig.VERSION_NAME, "журнал очищен вручную, " + title());
                    logSettingsSnapshot("настройки после очистки журнала");
                    mirrorActLog();
                    toast("Журнал действий очищен");
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private void saveActLog(String text) {
        // Папка на флешке выбрана — там уже лежит живой файл этой прошивки, и плодить рядом
        // «obd-panel-actions-20261209-093000.txt» незачем: именно от этих копий и была путаница.
        // Просто догоняем файл до последней строки и показываем, как он называется.
        if (prefs.getString("log_tree_uri", null) != null) {
            mirrorActLog();
            ActLog.act("журнал догнан на флешке: " + LOG_DIR_NAME + "/" + ActLog.fileName());
            new AlertDialog.Builder(this)
                    .setTitle("Журнал действий")
                    .setMessage("На флешке: " + LOG_DIR_NAME + "/" + ActLog.fileName()
                            + "\nОбновлён только что, " + (text.length() / 1024) + " КБ."
                            + "\n\nЭто единственный файл этой прошивки — забирайте его целиком."
                            + "\n\nВнутри приложения: " + ActLog.path())
                    .setPositiveButton("Отправить", (d, w) -> {
                        String tail = text.length() > 150000 ? text.substring(text.length() - 150000) : text;
                        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_SUBJECT, "Журнал действий " + title())
                                .putExtra(Intent.EXTRA_TEXT, tail);
                        try {
                            startActivity(Intent.createChooser(send, "Отправить журнал"));
                        } catch (Exception e) {
                            toast("Нет приложения для отправки");
                        }
                    })
                    .setNegativeButton("Закрыть", null)
                    .show();
            return;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "obd-panel-" + BuildConfig.VERSION_NAME + "-actions-" + stamp + ".txt";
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
            ActLog.err("сохранение журнала действий", e);
            where = null;
        }
        String usb = writeToLogFolder(name, "text/plain", textBytesOrEmpty(text));
        final String saved = where;
        new AlertDialog.Builder(this)
                .setTitle("Журнал действий")
                .setMessage((saved != null ? "Сохранён: " + saved : "Файл сохранить не удалось, но журнал можно отправить.")
                        + (usb != null ? "\nКопия: " + usb : "")
                        + "\n\nПостоянный файл: " + ActLog.path())
                .setPositiveButton("Отправить", (d, w) -> {
                    String tail = text.length() > 150000 ? text.substring(text.length() - 150000) : text;
                    Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "Журнал действий OBD Панели")
                            .putExtra(Intent.EXTRA_TEXT, tail);
                    try {
                        startActivity(Intent.createChooser(send, "Отправить журнал действий"));
                    } catch (Exception e) {
                        toast("Нет приложения для отправки");
                    }
                })
                .setNegativeButton("Закрыть", null)
                .show();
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
        String name = "obd-panel-" + BuildConfig.VERSION_NAME + "-rec-" + stamp + ".csv";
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
        ActLog.tap("кнопка записи экрана (REC)");
        if (recording) {
            ActLog.act("запись уже идёт — ничего не делаем");
            return;
        }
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
            setRecordingUi(true);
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
        ActLog.state("запись экрана остановлена");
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
        setRecordingUi(false);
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
                .setTitle(title())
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
        runOnUiThread(() -> {
            toast(ok
                    ? "Сброс выполнен — ЭБУ подтвердил"
                    : "ЭБУ не подтвердил сброс — проверьте подключение (зажигание включено, двигатель заглушён) и попробуйте ещё раз");
            if (!ok) return;
            // ЭБУ подтвердил сброс — полосу убираем сразу, не дожидаясь следующего обхода кодов.
            // Биты в памяти блок гасит сам через несколько циклов прогрева, и ждать их незачем.
            acknowledgeFaults("сброс ЭБУ подтверждён");
        });
    }

    /**
     * Сброс требует заглушённого двигателя при включённом зажигании — на работающем мотор ЭБУ
     * команду не примет. Поэтому кнопка «Сбросить» заперта, пока обороты не нулевые, а состояние
     * в окне обновляется раз в секунду: заглушил, не закрывая окно, — кнопка сама отперлась.
     *
     * Чтение кодов этого не требует и работает на заведённом: биты ошибок лежат в обычных
     * адресах памяти ЭБУ и читаются тем же запросом, что и обороты.
     */
    @Override
    public void onClearWarning(final String warning) {
        runOnUiThread(() -> {
            if (isFinishing()) return;
            final TextView msg = new TextView(this);
            msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            msg.setTextColor(0xFFE6EDF3);
            msg.setPadding(dp(22), dp(12), dp(22), dp(8));
            ScrollView sc = new ScrollView(this);
            sc.addView(msg);

            final AlertDialog dlg = new AlertDialog.Builder(this)
                    .setTitle("Сбросить ЭБУ?")
                    .setView(sc)
                    .setPositiveButton("Сбросить", (d, w) -> {
                        if (session != null && session.isConnected()) session.requestClear();
                        else toast("Нет связи с ЭБУ");
                    })
                    .setNegativeButton("Отмена", null)
                    .create();

            final Runnable tick = new Runnable() {
                @Override
                public void run() {
                    if (!dlg.isShowing()) return;
                    Double rpm = lastValues.get(Ids.RPM);
                    Long seen = lastSeenAt.get(Ids.RPM);
                    boolean fresh = seen != null && System.currentTimeMillis() - seen <= 3000;
                    boolean running = fresh && rpm != null && rpm >= ENGINE_RUNNING_RPM;
                    String state;
                    if (running) {
                        state = "⚠ ДВИГАТЕЛЬ РАБОТАЕТ"
                                + String.format(Locale.US, ", %.0f об/мин", rpm)
                                + "\n\nНа работающем двигателе ЭБУ команду сброса не примет. "
                                + "Заглушите машину, оставьте зажигание включённым и адаптер подключённым — "
                                + "кнопка «Сбросить» отопрётся сама, окно закрывать не нужно.";
                    } else if (!fresh) {
                        // обороты не приходят: зажигание выключено или связь потеряна. Запирать не
                        // будем — команда всё равно не пройдёт, но и врать про «можно» нельзя
                        state = "Оборотов от ЭБУ нет — похоже, зажигание выключено или нет связи.\n\n"
                                + "Для сброса нужно: двигатель заглушён, зажигание включено, адаптер подключён.";
                    } else {
                        state = "✓ Двигатель заглушён, зажигание включено — можно сбрасывать.";
                    }
                    msg.setText(state + "\n\n" + warning);
                    Button ok = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
                    if (ok != null) {
                        ok.setEnabled(!running);
                        ok.setAlpha(running ? 0.4f : 1f);
                    }
                    handler.postDelayed(this, 1000);
                }
            };
            dlg.setOnShowListener(d -> tick.run());
            dlg.setOnDismissListener(d -> handler.removeCallbacks(tick));
            dlg.show();
            ActLog.act("окно сброса ЭБУ открыто, двигатель "
                    + (engineRunning() ? "работает — кнопка заперта" : "заглушён — сброс доступен"));
        });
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

    private void onDtcClick() {
        if (session == null || !session.isConnected()) {
            toast("Сначала подключитесь к автомобилю");
            return;
        }
        toast("Читаю ошибки…");
        session.requestDtc();
    }

    private void toast(String s) {
        // всё, что приложение сказало человеку, попадает в журнал: это чаще всего и есть «не сработало»
        ActLog.add("СООБЩЕНИЕ: " + s);
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ---------- выбор подключения ----------

    private void showConnectionDialog() {
        String[] items = {"OpenPort 2.0 по USB (Subaru)", "ELM327 по Bluetooth", "ELM327 по Wi-Fi",
                "Демо-режим (без автомобиля)"};
        new AlertDialog.Builder(this)
                .setTitle("Как подключиться к автомобилю?")
                .setItems(items, (d, which) -> {
                    ActLog.tap("способ подключения «" + items[which] + "»");
                    if (which == 0) {
                        demoNow = false;
                        prefs.edit().putString("mode", "usb").apply();
                        startSession();
                    } else if (which == 1) {
                        demoNow = false;
                        showBtPicker();
                    } else if (which == 2) {
                        demoNow = false;
                        showWifiDialog();
                    } else {
                        // в настройки не пишем: демо держится до закрытия программы
                        demoNow = true;
                        ActLog.act("демо-режим включён на этот запуск, настройки подключения не тронуты");
                        toast("Демо-режим до закрытия программы — показания выдуманные");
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
