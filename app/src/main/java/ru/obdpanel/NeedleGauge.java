package ru.obdpanel;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.view.View;

import java.util.Locale;

/**
 * Круглый стрелочный прибор: хромированный ободок, глубокий чёрный циферблат с бликом,
 * неоновая подсветка шкалы, светящаяся стрелка с разгорающейся полосой и шлейфом, обтекаемое цифровое окно.
 * Неподвижная часть рисуется один раз в картинку, на каждом кадре — только дуга, стрелка и цифры.
 */
public class NeedleGauge extends View {
    private static final float START = 135f, SWEEP = 270f;
    private static final int RED = 0xFFFF2D2D;
    private static final int BLUE = 0xFF2E9CFF;
    private static final int GREEN = 0xFF32E07A;
    private static final int YELLOW = 0xFFFFC72D;

    /** Цвет подсветки всех приборов. */
    public static int accent = RED;

    /** Дизайн панели: влияет на ободок и фон циферблата (цвет подсветки/стрелки — отдельная настройка {@link #accent}). */
    public static final int THEME_CHROME = 0;   // хром-неон (как было)
    public static final int THEME_DEFI = 1;     // чёрный плоский ободок, Defi-стиль
    public static final int THEME_MEDUSA = 2;   // карбон, оранжевый акцент
    public static final int THEME_RED = 3;      // фирменная, красный ободок
    public static final int THEME_WHITE = 4;    // фирменная, белый ободок
    public static int theme = THEME_CHROME;

    private static int themeRingColor(int t) {
        switch (t) {
            case THEME_DEFI: return 0xFF1A1D21;
            case THEME_MEDUSA: return 0xFF2B2E26;
            case THEME_RED: return 0xFFC8171C;
            case THEME_WHITE: return 0xFFE8ECF0;
            default: return 0xFF3C4248;
        }
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF oval = new RectF();
    private final RectF box = new RectF();
    private final Path path = new Path();
    private final Path window = new Path();
    private final Matrix matrix = new Matrix();
    private final Typeface numbers = Typeface.create("sans-serif-condensed", Typeface.BOLD);
    private final Typeface captions = Typeface.create("sans-serif-condensed", Typeface.NORMAL);

    private String label = "", unit = "";
    private float min = 0, max = 100, major = 10, warn = Float.MAX_VALUE, labelDiv = 1;
    private int minor = 5, decimals = 0, labelDecimals = 0;
    private float target = Float.NaN, shown = Float.NaN, trail = Float.NaN;
    private long lastFrameAtNs;
    private boolean alarm;

    // удержание пика на цифровом табло (стрелка при этом продолжает жить по реальному значению)
    private boolean peakHoldEnabled;
    private float heldPeak = Float.NaN;
    private long heldPeakAtNs;
    private static final long PEAK_HOLD_NS = 5_000_000_000L;
    private boolean zoneMode;
    private float zoneCold = Float.NaN;
    private Bitmap cache;
    private int cacheAccent;
    private int cacheTheme = -1;
    private boolean cacheGlow;

    /** Внешняя светящаяся подсветка вокруг корпуса прибора (ореол за ободком). Выключена по умолчанию. */
    public static boolean outerGlow = false;

    // "шлейф прогрева" — отдельная полупрозрачная подсветка у шкалы, не меняющая цвет стрелки/ободка
    private boolean warmOn;
    private float warmCold = Float.NaN, warmReady = Float.NaN;
    private int warmStyle = Trail.SHAPE_RAGGED;
    private int warmColdColor = Trail.DEF_COLD, warmMidColor = Trail.DEF_MID, warmReadyColor = Trail.DEF_READY;
    private float warmIntensity = 1f;
    private static final int WARM_SEG = 22;
    private static final float[] WARM_JITTER_R = new float[WARM_SEG];
    private static final boolean[] WARM_SKIP = new boolean[WARM_SEG];

    static {
        java.util.Random rnd = new java.util.Random(777);
        for (int i = 0; i < WARM_SEG; i++) {
            WARM_JITTER_R[i] = rnd.nextFloat();
            WARM_SKIP[i] = rnd.nextFloat() < 0.18f;
        }
    }

    public NeedleGauge(Context c) {
        super(c);
        text.setTextAlign(Paint.Align.CENTER);
    }

    /**
     * @param major         шаг подписанных делений
     * @param minor         на сколько частей делится шаг
     * @param labelDiv      на что делить числа на шкале (обороты пишутся в тысячах)
     * @param labelDecimals знаков после запятой у чисел на шкале
     * @param decimals      знаков после запятой у цифрового значения
     * @param warn          с какого значения начинается красная зона
     */
    public void configure(String label, String unit, float min, float max, float major, int minor,
                          float labelDiv, int labelDecimals, int decimals, float warn) {
        this.label = label;
        this.unit = unit;
        this.min = min;
        this.max = max;
        this.major = major;
        this.minor = minor;
        this.labelDiv = labelDiv;
        this.labelDecimals = labelDecimals;
        this.decimals = decimals;
        this.warn = warn;
        target = Float.NaN;
        shown = Float.NaN;
        trail = Float.NaN;
        cache = null;
        invalidate();
    }

    /** Сдвигает начало красной зоны (критическое значение, заданное водителем). */
    public void setWarn(float warn) {
        if (this.warn == warn) return;
        this.warn = warn;
        cache = null;
        invalidate();
    }

    /**
     * Цветовые зоны (как на приборах тюнинга): синий, пока значение ниже {@code cold}
     * (мотор/жидкость не прогрелись), зелёный — рабочий диапазон, жёлтый — близко
     * к критическому значению, красный — за ним. Если выключено, используется единый
     * цвет подсветки {@link #accent}.
     */
    public void setZoneMode(boolean on, float cold) {
        if (zoneMode == on && zoneCold == cold) return;
        zoneMode = on;
        zoneCold = cold;
        invalidate();
    }

    /**
     * Шлейф прогрева: короткая полупрозрачная подсветка у шкалы, которая тянется чуть позади
     * стрелки и меняет цвет по мере прогрева параметра (холодно → прогрев → готово).
     * Стрелка и ободок остаются в фиксированном цвете подсветки — этот эффект на них не влияет.
     */
    public void configureWarm(boolean on, float cold, float ready, int style,
                               int coldColor, int midColor, int readyColor, float intensity) {
        warmOn = on;
        warmCold = cold;
        warmReady = ready;
        warmStyle = style;
        warmColdColor = coldColor;
        warmMidColor = midColor;
        warmReadyColor = readyColor;
        warmIntensity = intensity;
        invalidate();
    }

    /** Тревога: значение вышло за заданный порог — прибор краснеет и пульсирует. */
    public void setAlarm(boolean on) {
        if (alarm == on) return;
        alarm = on;
        invalidate();
    }

    public void setValue(float v) {
        target = v;
        if (Float.isNaN(shown)) {
            shown = Math.max(min, Math.min(max, v));
            trail = shown;
        }
        if (peakHoldEnabled && (Float.isNaN(heldPeak) || v >= heldPeak)) {
            heldPeak = v;
            heldPeakAtNs = System.nanoTime();
        }
        invalidate();
    }

    public void clear() {
        target = Float.NaN;
        shown = Float.NaN;
        trail = Float.NaN;
        heldPeak = Float.NaN;
        invalidate();
    }

    /**
     * Включает удержание пика на цифровом табло: когда показание достигает нового максимума,
     * а затем начинает падать, цифра 5 секунд держит пиковое значение (с бейджем «ПИК» и
     * кольцом обратного отсчёта), пока стрелка как и раньше живёт по реальному значению.
     */
    public void setPeakHold(boolean on) {
        if (peakHoldEnabled == on) return;
        peakHoldEnabled = on;
        heldPeak = Float.NaN;
        invalidate();
    }

    private float angle(float v) {
        float f = (Math.max(min, Math.min(max, v)) - min) / (max - min);
        return START + SWEEP * f;
    }

    private static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | (a << 24);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        cache = null;
    }

    private void stroke(float width, int color, Paint.Cap cap) {
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        p.setStrokeCap(cap);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
    }

    private void fill(int color) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
    }

    /** Светящаяся дуга: три слоя от широкого прозрачного к узкому яркому. */
    private void glowArc(Canvas c, float cx, float cy, float rad, float from, float sweep, float width, int color) {
        oval.set(cx - rad, cy - rad, cx + rad, cy + rad);
        stroke(width * 4.2f, alpha(color, 30), Paint.Cap.ROUND);
        c.drawArc(oval, from, sweep, false, p);
        stroke(width * 2.3f, alpha(color, 80), Paint.Cap.ROUND);
        c.drawArc(oval, from, sweep, false, p);
        stroke(width, color, Paint.Cap.ROUND);
        c.drawArc(oval, from, sweep, false, p);
    }

    /**
     * Рисует короткий полупрозрачный "шлейф прогрева" у шкалы, не задевая стрелку и ободок.
     * {@code fromDeg}/{@code spanDeg} — угловой диапазон (хвост → у стрелки);
     * {@code style} — {@link Trail#SHAPE_RAGGED}, {@link Trail#SHAPE_CLOUD} или {@link Trail#SHAPE_STEPPED}.
     */
    private void drawWarmTrail(Canvas c, float cx, float cy, float rBase, float fromDeg, float spanDeg,
                                int color, int style, float intensity) {
        if (spanDeg <= 0.5f || intensity <= 0f) return;
        float bandIn = rBase * 0.66f, bandOut = rBase * 0.98f;
        int fillA = Math.max(0, Math.min(255, (int) (38 * intensity)));
        if (fillA <= 2) return;

        if (style == Trail.SHAPE_CLOUD) {
            for (int i = 0; i < WARM_SEG; i++) {
                float t = i / (float) (WARM_SEG - 1);
                float deg = fromDeg + spanDeg * t;
                double rad = Math.toRadians(deg);
                float rr = bandIn + (bandOut - bandIn) * (0.25f + 0.7f * WARM_JITTER_R[i]);
                float px = cx + (float) Math.cos(rad) * rr;
                float py = cy + (float) Math.sin(rad) * rr;
                float cr = rBase * 0.055f * (0.5f + t) * (0.6f + 0.6f * WARM_JITTER_R[(i + 5) % WARM_SEG]);
                int a = Math.max(0, Math.min(255, (int) (fillA * 1.6f * (0.25f + 0.9f * t))));
                fill(alpha(color, a));
                c.drawCircle(px, py, cr, p);
            }
            return;
        }

        path.reset();
        boolean first = true;
        for (int i = 0; i <= WARM_SEG; i++) {
            float t = i / (float) WARM_SEG;
            double rad = Math.toRadians(fromDeg + spanDeg * t);
            float px = cx + (float) Math.cos(rad) * bandOut, py = cy + (float) Math.sin(rad) * bandOut;
            if (first) {
                path.moveTo(px, py);
                first = false;
            } else {
                path.lineTo(px, py);
            }
        }
        for (int i = WARM_SEG; i >= 0; i--) {
            float t = i / (float) WARM_SEG;
            double rad = Math.toRadians(fromDeg + spanDeg * t);
            float depth;
            if (style == Trail.SHAPE_STEPPED) {
                int block = Math.min(4, (int) (t * 5));
                depth = 0.16f + 0.5f * (block / 4f);
            } else {
                float j = WARM_JITTER_R[i % WARM_SEG];
                depth = (0.15f + 0.6f * j) * (0.35f + 0.85f * (1f - t * 0.5f));
                if (WARM_SKIP[i % WARM_SEG] && t < 0.85f) depth *= 1.6f;
            }
            float rr = bandOut - (bandOut - bandIn) * Math.min(1f, depth);
            float px = cx + (float) Math.cos(rad) * rr, py = cy + (float) Math.sin(rad) * rr;
            path.lineTo(px, py);
        }
        path.close();

        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        SweepGradient g = new SweepGradient(cx, cy, new int[]{alpha(color, 0), alpha(color, fillA)}, new float[]{0f, 1f});
        matrix.setRotate(fromDeg, cx, cy);
        g.setLocalMatrix(matrix);
        p.setShader(g);
        c.drawPath(path, p);
        p.setShader(null);
    }

    /** Текст с ореолом цвета подсветки. */
    private void glowText(Canvas c, String s, float x, float y, float size, int color, int glow) {
        text.setTypeface(numbers);
        text.setTextSize(size);
        text.setStyle(Paint.Style.STROKE);
        text.setStrokeJoin(Paint.Join.ROUND);
        text.setStrokeWidth(size * 0.22f);
        text.setColor(alpha(glow, 34));
        c.drawText(s, x, y, text);
        text.setStrokeWidth(size * 0.10f);
        text.setColor(alpha(glow, 70));
        c.drawText(s, x, y, text);
        text.setStyle(Paint.Style.FILL);
        text.setColor(color);
        c.drawText(s, x, y, text);
    }

    /** Обтекаемое окно — суперэллипс: нечто среднее между овалом и квадратом со скруглёнными углами. */
    private void squircle(Path out, float cx, float cy, float a, float b) {
        out.reset();
        final double e = 2.0 / 3.4;
        for (int i = 0; i < 72; i++) {
            double t = Math.PI * 2 * i / 72;
            double c = Math.cos(t), s = Math.sin(t);
            float x = cx + (float) (a * Math.signum(c) * Math.pow(Math.abs(c), e));
            float y = cy + (float) (b * Math.signum(s) * Math.pow(Math.abs(s), e));
            if (i == 0) out.moveTo(x, y);
            else out.lineTo(x, y);
        }
        out.close();
    }

    /** Неподвижная часть прибора. */
    private void drawStatic(Canvas c, float cx, float cy, float half) {
        float r = half * 0.90f;
        int acc = accent;

        // ореол подсветки вокруг корпуса (снаружи ободка) — отдельная настройка, по умолчанию выключена
        if (outerGlow) {
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(cx, cy, half, new int[]{alpha(acc, 0), alpha(acc, 0), alpha(acc, 120), alpha(acc, 0)},
                    new float[]{0f, 0.74f, 0.905f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, half, p);
        }

        // ободок: хром-неон (хромированная развёртка) или плоское кольцо (Defi/Medusa/фирменные)
        if (theme == THEME_CHROME) {
            p.setShader(new SweepGradient(cx, cy, new int[]{0xFF8C959D, 0xFF2A2F34, 0xFF0E1012, 0xFF5D666E,
                    0xFFF4F7F9, 0xFF6E777F, 0xFF16191C, 0xFF3C4248, 0xFFC9D0D6, 0xFF8C959D}, null));
            c.drawCircle(cx, cy, r, p);
            stroke(r * 0.008f, 0xFF000000, Paint.Cap.BUTT);
            c.drawCircle(cx, cy, r, p);
            fill(0xFF040506);
            c.drawCircle(cx, cy, r * 0.935f, p);
            // вторая, тонкая хромированная кромка у самого циферблата
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(r * 0.012f);
            p.setShader(new SweepGradient(cx, cy, new int[]{0xFF2A2F34, 0xFFDDE3E8, 0xFF3C4248, 0xFF0E1012,
                    0xFF8C959D, 0xFFF4F7F9, 0xFF2A2F34}, null));
            c.drawCircle(cx, cy, r * 0.900f, p);
            p.setShader(null);
        } else {
            int ring = themeRingColor(theme);
            fill(ring);
            c.drawCircle(cx, cy, r, p);
            stroke(r * 0.008f, 0xFF000000, Paint.Cap.BUTT);
            c.drawCircle(cx, cy, r, p);
            fill(0xFF040506);
            c.drawCircle(cx, cy, r * 0.935f, p);
            // тонкая кромка того же цвета — объём без хромированной развёртки
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(r * 0.012f);
            p.setShader(new SweepGradient(cx, cy,
                    new int[]{alpha(ring, 150), ring, alpha(ring, 90), ring}, null));
            c.drawCircle(cx, cy, r * 0.900f, p);
            p.setShader(null);
        }

        // неоновое кольцо под ободком
        glowArc(c, cx, cy, r * 0.918f, 0, 360, r * 0.008f, acc);

        // циферблат
        float rf = r * 0.895f;
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(cx, cy + r * 0.30f, r * 1.25f, new int[]{0xFF1D242B, 0xFF0C0F12, 0xFF020303},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, rf, p);
        // тень под ободком — циферблат кажется утопленным
        stroke(r * 0.05f, 0x99000000, Paint.Cap.BUTT);
        c.drawCircle(cx, cy, rf - r * 0.025f, p);

        // плоский карбон (Medusa-тема) — диагональное плетение поверх чёрного циферблата
        if (theme == THEME_MEDUSA) {
            c.save();
            path.reset();
            path.addCircle(cx, cy, rf - r * 0.025f, Path.Direction.CW);
            c.clipPath(path);
            stroke(r * 0.016f, 0x12FFFFFF, Paint.Cap.BUTT);
            for (float off = -rf * 2.2f; off < rf * 2.2f; off += r * 0.052f) {
                c.drawLine(cx - rf + off, cy - rf, cx - rf + off + rf * 2.4f, cy + rf, p);
            }
            stroke(r * 0.016f, 0x0CFFFFFF, Paint.Cap.BUTT);
            for (float off = -rf * 2.2f; off < rf * 2.2f; off += r * 0.052f) {
                c.drawLine(cx + rf - off, cy - rf, cx + rf - off - rf * 2.4f, cy + rf, p);
            }
            c.restore();
        }

        // отсвет подсветки на нижней части циферблата
        c.save();
        path.reset();
        path.addCircle(cx, cy, rf - r * 0.012f, Path.Direction.CW);
        c.clipPath(path);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(cx, cy + r * 1.05f, r * 0.95f, alpha(acc, 70), alpha(acc, 0), Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, rf, p);
        c.restore();
        // выпуклая центральная площадка
        p.setShader(new RadialGradient(cx, cy - r * 0.18f, r * 0.62f, new int[]{0xFF222A32, 0xFF0B0E11, 0xFF050607},
                new float[]{0f, 0.7f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r * 0.40f, p);
        stroke(r * 0.006f, 0xFF000000, Paint.Cap.BUTT);
        c.drawCircle(cx, cy, r * 0.405f, p);
        stroke(r * 0.004f, alpha(acc, 120), Paint.Cap.BUTT);
        c.drawCircle(cx, cy, r * 0.418f, p);

        // шкала
        float rs = r * 0.80f;
        int nMajor = Math.max(1, Math.round((max - min) / major));
        int total = nMajor * minor;
        for (int i = 0; i <= total; i++) {
            float v = min + i * major / minor;
            boolean red = v >= warn - 0.0001f;
            double a = Math.toRadians(angle(v));
            float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
            boolean big = i % minor == 0;
            boolean mid = !big && minor % 2 == 0 && i % (minor / 2) == 0;
            float len = big ? r * 0.105f : mid ? r * 0.07f : r * 0.045f;
            float x1 = cx + cos * rs, y1 = cy + sin * rs, x2 = cx + cos * (rs - len), y2 = cy + sin * (rs - len);
            if (big) {
                stroke(r * 0.055f, alpha(red ? RED : acc, 46), Paint.Cap.ROUND);
                c.drawLine(x1, y1, x2, y2, p);
                stroke(r * 0.022f, red ? RED : 0xFFFFFFFF, Paint.Cap.BUTT);
            } else {
                stroke(r * 0.009f, red ? RED : 0xFF93A0AC, Paint.Cap.BUTT);
            }
            c.drawLine(x1, y1, x2, y2, p);
            if (big) {
                float rt = rs - r * 0.235f;
                String s = String.format(Locale.US, "%." + labelDecimals + "f", v / labelDiv);
                glowText(c, s, cx + cos * rt, cy + sin * rt + r * 0.044f, r * 0.125f,
                        red ? 0xFFFF5A5A : 0xFFFFFFFF, red ? RED : acc);
            }
        }
        // красная зона
        if (warn < max) {
            float a = angle(Math.max(warn, min));
            float rr = rs + r * 0.018f;
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
            stroke(r * 0.075f, alpha(RED, 40), Paint.Cap.BUTT);
            c.drawArc(oval, a, START + SWEEP - a, false, p);
            stroke(r * 0.030f, RED, Paint.Cap.BUTT);
            c.drawArc(oval, a, START + SWEEP - a, false, p);
        }

        // подписи
        text.setStyle(Paint.Style.FILL);
        text.setTypeface(captions);
        text.setColor(0xFF93A0AC);
        text.setTextSize(r * 0.082f);
        c.drawText(label, cx, cy + r * 0.30f, text);
        float bw = r * 0.37f, bh = r * 0.15f, by = cy + r * 0.585f;
        text.setTextSize(r * 0.085f);
        c.drawText(unit, cx, by + bh + r * 0.095f, text);

        // обтекаемое цифровое окно
        squircle(window, cx, by, bw, bh);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0, by - bh, 0, by + bh, new int[]{0xFF000000, 0xFF0A0D10, alpha(acc, 0x30)},
                new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(window, p);
        stroke(r * 0.045f, alpha(acc, 24), Paint.Cap.BUTT);
        c.drawPath(window, p);
        stroke(r * 0.022f, alpha(acc, 60), Paint.Cap.BUTT);
        c.drawPath(window, p);
        stroke(r * 0.008f, acc, Paint.Cap.BUTT);
        c.drawPath(window, p);

        // блик стекла в верхней половине
        c.save();
        path.reset();
        path.addCircle(cx, cy, rf, Path.Direction.CW);
        c.clipPath(path);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0, cy - rf, 0, cy - r * 0.30f, 0x1EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        oval.set(cx - r * 0.80f, cy - r * 1.20f, cx + r * 0.80f, cy - r * 0.34f);
        c.drawOval(oval, p);
        c.restore();
        p.setShader(null);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        float half = Math.min(w, h) / 2f;
        float cx = w / 2f, cy = h / 2f;
        if (half <= 4) return;
        float r = half * 0.90f;
        int acc = accent;

        if (cache == null || cache.getWidth() != w || cache.getHeight() != h
                || cacheAccent != acc || cacheTheme != theme || cacheGlow != outerGlow) {
            cache = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            cacheAccent = acc;
            cacheTheme = theme;
            cacheGlow = outerGlow;
            drawStatic(new Canvas(cache), cx, cy, half);
        }
        canvas.drawBitmap(cache, 0, 0, bmp);

        boolean has = !Float.isNaN(target);
        boolean hot = has && (target >= warn || alarm);
        int live;
        if (zoneMode && has) {
            if (!Float.isNaN(zoneCold) && target < zoneCold) live = BLUE;
            else if (hot) live = RED;
            else if (warn < Float.MAX_VALUE && target >= warn - (max - min) * 0.10f) live = YELLOW;
            else live = GREEN;
        } else {
            live = hot ? RED : acc;
        }
        float rs = r * 0.80f;

        // тревога: пульсирующее красное кольцо по краю циферблата
        if (alarm) {
            float k = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() / 140.0);
            stroke(r * 0.10f, alpha(RED, 40 + (int) (70 * k)), Paint.Cap.BUTT);
            canvas.drawCircle(cx, cy, r * 0.84f, p);
            stroke(r * 0.03f, alpha(RED, 120 + (int) (135 * k)), Paint.Cap.BUTT);
            canvas.drawCircle(cx, cy, r * 0.885f, p);
            postInvalidateOnAnimation();
        }

        // полоса за стрелкой: тусклая в начале шкалы, яркая у стрелки, и чем выше значение — тем сильнее
        float ra = r * 0.855f;
        if (has) {
            float f = (Math.max(min, Math.min(max, shown)) - min) / (max - min);
            float sw = angle(shown) - START;
            float base = r * 0.017f * (0.8f + 0.7f * f);
            oval.set(cx - ra, cy - ra, cx + ra, cy + ra);
            if (sw > 0.5f) {
                SweepGradient g = new SweepGradient(cx, cy,
                        new int[]{alpha(live, 26 + (int) (50 * f)), live, alpha(live, 0), alpha(live, 0)},
                        new float[]{0f, (sw + 2f) / 360f, Math.min(0.999f, (sw + 2.6f) / 360f), 1f});
                matrix.setRotate(START - 2f, cx, cy);
                g.setLocalMatrix(matrix);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.BUTT);
                p.setShader(g);
                p.setColor(0x38FFFFFF);
                p.setStrokeWidth(base * 5f);
                canvas.drawArc(oval, START, sw, false, p);
                p.setColor(0x80FFFFFF);
                p.setStrokeWidth(base * 2.5f);
                canvas.drawArc(oval, START, sw, false, p);
                p.setColor(0xFFFFFFFF);
                p.setStrokeWidth(base);
                canvas.drawArc(oval, START, sw, false, p);
                p.setShader(null);
            }
            // шлейф: при резком движении полоса между прежним и новым положением вспыхивает
            if (!Float.isNaN(trail)) {
                float d = angle(shown) - angle(trail);
                if (Math.abs(d) > 1.2f) {
                    int al = Math.min(170, 40 + (int) (Math.abs(d) * 5));
                    stroke(base * 4.2f, alpha(live, al / 2), Paint.Cap.BUTT);
                    canvas.drawArc(oval, angle(trail), d, false, p);
                    stroke(base * 1.8f, alpha(0xFFFFFFFF, al), Paint.Cap.BUTT);
                    canvas.drawArc(oval, angle(trail), d, false, p);
                }
            }
            // шлейф прогрева: отдельная подсветка у шкалы, не затрагивающая стрелку/ободок
            if (warmOn) {
                float spanDeg = Math.min(SWEEP * 0.5f, (20f / (max - min)) * SWEEP);
                float curAngle = angle(shown);
                float fromDeg = curAngle - spanDeg;
                int wc;
                if (!Float.isNaN(warmCold) && shown < warmCold) wc = warmColdColor;
                else if (!Float.isNaN(warmReady) && shown < warmReady) wc = warmMidColor;
                else wc = warmReadyColor;
                drawWarmTrail(canvas, cx, cy, rs, fromDeg, spanDeg, wc, warmStyle, warmIntensity);
            }
            // раскалённая точка на конце полосы
            double ha = Math.toRadians(angle(shown));
            float hx = cx + (float) Math.cos(ha) * ra, hy = cy + (float) Math.sin(ha) * ra;
            float k = 0.8f + 0.7f * f;
            fill(alpha(live, 40));
            canvas.drawCircle(hx, hy, r * 0.055f * k, p);
            fill(alpha(live, 110));
            canvas.drawCircle(hx, hy, r * 0.032f * k, p);
            fill(0xFFFFFFFF);
            canvas.drawCircle(hx, hy, r * 0.013f * k, p);
        }

        // цифровое значение (с учётом возможного удержания пика)
        float by = cy + r * 0.585f;
        if (has) {
            float digitValue = target;
            boolean showingPeak = false;
            float peakRemainingFrac = 0f;
            if (peakHoldEnabled && !Float.isNaN(heldPeak)) {
                long elapsed = System.nanoTime() - heldPeakAtNs;
                if (elapsed < PEAK_HOLD_NS) {
                    digitValue = heldPeak;
                    showingPeak = true;
                    peakRemainingFrac = 1f - elapsed / (float) PEAK_HOLD_NS;
                }
            }
            glowText(canvas, String.format(Locale.US, "%." + decimals + "f", digitValue), cx, by + r * 0.086f,
                    r * 0.24f, 0xFFFFFFFF, live);
            if (showingPeak) {
                text.setStyle(Paint.Style.FILL);
                text.setTypeface(captions);
                text.setTextSize(r * 0.078f);
                text.setLetterSpacing(0.08f);
                text.setColor(alpha(live, 235));
                canvas.drawText("ПИК", cx, by - r * 0.175f, text);
                text.setLetterSpacing(0f);
                float ringR = r * 0.305f;
                float ringCy = by - r * 0.02f;
                oval.set(cx - ringR, ringCy - ringR, cx + ringR, ringCy + ringR);
                stroke(r * 0.013f, alpha(live, 60), Paint.Cap.ROUND);
                canvas.drawArc(oval, -90, 360, false, p);
                stroke(r * 0.013f, live, Paint.Cap.ROUND);
                canvas.drawArc(oval, -90, -360 * peakRemainingFrac, false, p);
                postInvalidateOnAnimation();
            }
        } else {
            text.setStyle(Paint.Style.FILL);
            text.setTypeface(numbers);
            text.setTextSize(r * 0.24f);
            text.setColor(0xFF4A535C);
            canvas.drawText("– –", cx, by + r * 0.086f, text);
        }

        // стрелка: тень, свечение, тело, светлая грань
        float a = angle(has ? shown : min);
        path.reset();
        path.moveTo(cx + rs * 1.0f, cy);
        path.lineTo(cx + r * 0.12f, cy - r * 0.026f);
        path.lineTo(cx - r * 0.22f, cy - r * 0.036f);
        path.lineTo(cx - r * 0.22f, cy + r * 0.036f);
        path.lineTo(cx + r * 0.12f, cy + r * 0.026f);
        path.close();
        if (has && !Float.isNaN(trail) && Math.abs(angle(shown) - angle(trail)) > 2f) {
            // призрак стрелки на прежнем месте — смазанный след движения
            canvas.save();
            canvas.rotate((angle(trail) + a) / 2f, cx, cy);
            fill(alpha(live, 38));
            canvas.drawPath(path, p);
            canvas.restore();
            canvas.save();
            canvas.rotate(angle(trail), cx, cy);
            fill(alpha(live, 20));
            canvas.drawPath(path, p);
            canvas.restore();
        }
        canvas.save();
        canvas.translate(r * 0.018f, r * 0.03f);
        canvas.rotate(a, cx, cy);
        fill(0x88000000);
        canvas.drawPath(path, p);
        canvas.restore();
        canvas.save();
        canvas.rotate(a, cx, cy);
        int nc = has ? live : 0xFF4A2020;
        if (has) {
            stroke(r * 0.085f, alpha(nc, 26), Paint.Cap.ROUND);
            canvas.drawPath(path, p);
            stroke(r * 0.040f, alpha(nc, 70), Paint.Cap.ROUND);
            canvas.drawPath(path, p);
        }
        fill(nc);
        canvas.drawPath(path, p);
        if (has) {
            stroke(r * 0.007f, 0xB3FFFFFF, Paint.Cap.ROUND);
            canvas.drawLine(cx + r * 0.14f, cy, cx + rs * 0.93f, cy, p);
        }
        canvas.restore();

        // ступица
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(cx - r * 0.035f, cy - r * 0.045f, r * 0.17f,
                new int[]{0xFFDDE3E8, 0xFF4B535B, 0xFF0A0C0E}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r * 0.115f, p);
        stroke(r * 0.01f, 0xFF000000, Paint.Cap.BUTT);
        canvas.drawCircle(cx, cy, r * 0.115f, p);
        fill(0xFF07090B);
        canvas.drawCircle(cx, cy, r * 0.055f, p);
        stroke(r * 0.009f, nc, Paint.Cap.BUTT);
        canvas.drawCircle(cx, cy, r * 0.055f, p);

        // плавное движение стрелки к новому значению; шлейф догоняет её с запозданием.
        // Скорость сходимости привязана к реальному времени (а не к доле за кадр) — иначе при
        // перерисовке реже 60 fps (а после коррекции наддува ×2 — ещё и при вдвое большей амплитуде
        // скачка) стрелка заметно отстаёт и «подтормаживает», прежде чем показать новое значение.
        if (has) {
            long now = System.nanoTime();
            float dtSec = lastFrameAtNs == 0 ? 0.016f : Math.min(0.2f, (now - lastFrameAtNs) / 1e9f);
            lastFrameAtNs = now;
            float goal = Math.max(min, Math.min(max, target));
            float eps = (max - min) * 0.0015f;
            boolean moving = false;
            // время, за которое стрелка проходит ~95% пути — не доля от расстояния за кадр
            float shownAlpha = 1f - (float) Math.exp(-dtSec / 0.05); // ~50 мс постоянная времени
            float d = goal - shown;
            if (Math.abs(d) > eps) {
                shown += d * shownAlpha;
                moving = true;
            } else {
                shown = goal;
            }
            if (Float.isNaN(trail)) trail = shown;
            float trailAlpha = 1f - (float) Math.exp(-dtSec / 0.14); // шлейф медленнее стрелки
            float td = shown - trail;
            if (Math.abs(td) > eps) {
                trail += td * trailAlpha;
                moving = true;
            } else {
                trail = shown;
            }
            if (moving) postInvalidateOnAnimation();
        }
    }
}
