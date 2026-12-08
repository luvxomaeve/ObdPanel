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
 * неоновая подсветка шкалы, светящаяся стрелка, обтекаемое цифровое окно.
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
    public static final int THEME_STI = 5;      // STI: ободок и вся шкала красные, без "спокойной" зоны
    public static final int THEME_GRADIENT = 6; // WRX: ободок градиентом от синего к красному у редлайна
    public static final int THEME_CLEAN = 7;    // чистый белый, без неонового кольца подсветки
    public static final int THEME_DOTTED = 8;   // шкала точками вместо чёрточек
    public static int theme = THEME_CHROME;

    private static int themeRingColor(int t) {
        switch (t) {
            case THEME_DEFI: return 0xFF1A1D21;
            case THEME_MEDUSA: return 0xFF2B2E26;
            case THEME_RED: return 0xFFC8171C;
            case THEME_WHITE: return 0xFFE8ECF0;
            case THEME_STI: return 0xFFE02020;
            case THEME_GRADIENT: return 0xFF2E9CFF;
            case THEME_CLEAN: return 0xFFE8ECF0;
            case THEME_DOTTED: return 0xFF8C959D;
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
    private float target = Float.NaN, shown = Float.NaN;
    private long lastFrameAtNs;
    private boolean alarm;
    private boolean alarmPulse = true;

    /**
     * Доля от доступного места, которую занимает сам циферблат. Когда верхняя панель кнопок
     * открыта, приборы поджимаются, когда свёрнута — разворачиваются во всю ширину ячейки.
     * Масштаб нужен отдельным полем: ширина ячейки задана раскладкой (три прибора в ряд),
     * и одной только освободившейся высотой диаметр не изменить.
     */
    private float sizeScale = 1f;
    private float cacheScale = 1f;
    private boolean cacheDepth;

    /**
     * Тест стрелки при первом запуске: стрелка быстро уходит на конец шкалы и возвращается.
     * Момент старта задаётся снаружи одинаковым для всех приборов, поэтому они идут синхронно.
     * 0 — теста нет.
     */
    private long sweepAtNs;
    private static final long SWEEP_UP_NS = 600000000L;
    private static final long SWEEP_HOLD_NS = 120000000L;
    private static final long SWEEP_DOWN_NS = 600000000L;

    // удержание пика на цифровом табло (стрелка при этом продолжает жить по реальному значению)
    private boolean peakHoldEnabled;
    private float heldPeak = Float.NaN;
    private long heldPeakAtNs;
    private static final long PEAK_HOLD_NS = 5_000_000_000L;
    private Bitmap cache;
    private int cacheAccent;
    private int cacheTheme = -1;
    private boolean cacheGlow;

    /** Внешняя светящаяся подсветка вокруг корпуса прибора (ореол за ободком). Выключена по умолчанию. */
    public static boolean outerGlow = false;

    /**
     * Объёмный вид: фаска на ободке со светом сверху-слева, утопленный циферблат с внутренней
     * тенью, купол стекла и отражённый свет снизу. Рисуется поверх готового прибора, поэтому
     * работает с любым стилем шкалы.
     */
    public static boolean depth3d = false;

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

    /** Тревога: значение вышло за заданный порог — прибор краснеет и пульсирует. */
    public void setAlarm(boolean on) {
        if (alarm == on) return;
        alarm = on;
        invalidate();
    }

    /**
     * Разрешена ли пульсация подсветки при тревоге (отдельная галочка в настройке порога).
     * Выключена — прибор просто краснеет, без «вздохов».
     */
    public void setAlarmPulse(boolean on) {
        if (alarmPulse == on) return;
        alarmPulse = on;
        invalidate();
    }

    /** Запускает тест стрелки: через delayMs она уйдёт на конец шкалы и вернётся обратно. */
    public void selfTest(long delayMs) {
        sweepAtNs = System.nanoTime() + delayMs * 1000000L;
        invalidate();
    }

    /** Доля шкалы, на которой стоит стрелка во время теста, либо NaN, когда теста нет. */
    private float sweepFraction() {
        if (sweepAtNs == 0) return Float.NaN;
        long t = System.nanoTime() - sweepAtNs;
        if (t < 0) return 0f;                       // ждём общего старта, стрелка внизу
        if (t < SWEEP_UP_NS) return ease(t / (float) SWEEP_UP_NS);
        t -= SWEEP_UP_NS;
        if (t < SWEEP_HOLD_NS) return 1f;
        t -= SWEEP_HOLD_NS;
        if (t < SWEEP_DOWN_NS) return 1f - ease(t / (float) SWEEP_DOWN_NS);
        sweepAtNs = 0;
        return Float.NaN;
    }

    /** Плавный разгон и торможение, чтобы стрелка не дёргалась на концах. */
    private static float ease(float x) {
        return (float) (0.5 - 0.5 * Math.cos(Math.PI * Math.max(0f, Math.min(1f, x))));
    }

    /** Доля размера циферблата от ячейки: 1 — во всю ячейку, меньше — поджатый прибор. */
    public void setSizeScale(float s) {
        s = Math.max(0.5f, Math.min(1f, s));
        if (Math.abs(s - sizeScale) < 0.001f) return;
        sizeScale = s;
        cache = null;
        invalidate();
    }

    public void setValue(float v) {
        target = v;
        if (Float.isNaN(shown)) {
            shown = Math.max(min, Math.min(max, v));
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
            p.setStyle(Paint.Style.FILL);
            if (theme == THEME_GRADIENT) {
                // от синего (холостые) через ободок к красному у верхней/правой части (ближе к редлайну)
                p.setShader(new SweepGradient(cx, cy, new int[]{0xFF2E9CFF, 0xFF2E9CFF, 0xFFE24B4A, 0xFF2E9CFF, 0xFF2E9CFF},
                        new float[]{0f, 0.55f, 0.74f, 0.80f, 1f}));
                c.drawCircle(cx, cy, r, p);
                p.setShader(null);
            } else {
                fill(ring);
                c.drawCircle(cx, cy, r, p);
            }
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

        // неоновое кольцо под ободком — у "чистого" стиля его нет совсем
        if (theme != THEME_CLEAN) {
            glowArc(c, cx, cy, r * 0.918f, 0, 360, r * 0.008f, acc);
        }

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
            boolean red = v >= warn - 0.0001f || theme == THEME_STI;
            double a = Math.toRadians(angle(v));
            float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
            boolean big = i % minor == 0;
            boolean mid = !big && minor % 2 == 0 && i % (minor / 2) == 0;
            float len = big ? r * 0.105f : mid ? r * 0.07f : r * 0.045f;
            float x1 = cx + cos * rs, y1 = cy + sin * rs, x2 = cx + cos * (rs - len), y2 = cy + sin * (rs - len);
            if (theme == THEME_DOTTED) {
                // точки вместо чёрточек: покрупнее на основных делениях
                fill(red ? RED : 0xFFCFD4D8);
                c.drawCircle(x1, y1, big ? r * 0.022f : mid ? r * 0.014f : r * 0.009f, p);
            } else if (big) {
                stroke(r * 0.055f, alpha(red ? RED : acc, 46), Paint.Cap.ROUND);
                c.drawLine(x1, y1, x2, y2, p);
                stroke(r * 0.022f, red ? RED : 0xFFFFFFFF, Paint.Cap.BUTT);
                c.drawLine(x1, y1, x2, y2, p);
            } else {
                stroke(r * 0.009f, red ? RED : 0xFF93A0AC, Paint.Cap.BUTT);
                c.drawLine(x1, y1, x2, y2, p);
            }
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

        if (depth3d) drawDepth(c, cx, cy, r, rf);
    }

    /**
     * Объём поверх готового прибора: свет падает сверху-слева. Ободок получает фаску (светлый
     * верх-лево, тёмный низ-право), циферблат — внутреннюю тень по краю, то есть кажется
     * утопленным под стекло, а сверху ложится купол стекла и отражённый свет по нижней кромке.
     */
    private void drawDepth(Canvas c, float cx, float cy, float r, float rf) {
        // фаска ободка
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.080f);
        p.setShader(new LinearGradient(cx - r * 0.75f, cy - r * 0.75f, cx + r * 0.75f, cy + r * 0.75f,
                new int[]{0x72FFFFFF, 0x1EFFFFFF, 0x00000000, 0x4D000000, 0x9E000000},
                new float[]{0f, 0.24f, 0.5f, 0.76f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r * 0.958f, p);
        p.setShader(null);

        c.save();
        path.reset();
        path.addCircle(cx, cy, rf, Path.Direction.CW);
        c.clipPath(path);

        // внутренняя тень: циферблат утоплен, темнее всего у верхнего края
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(cx, cy - r * 0.16f, rf * 1.14f,
                new int[]{0x00000000, 0x00000000, 0x3D000000, 0x8A000000},
                new float[]{0f, 0.58f, 0.84f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, rf, p);

        // купол стекла — мягкое пятно света сверху-слева
        p.setShader(new RadialGradient(cx - r * 0.34f, cy - r * 0.52f, r * 1.02f,
                new int[]{0x2BFFFFFF, 0x12FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, rf, p);
        p.setShader(null);

        // отражённый свет по нижней кромке стекла
        oval.set(cx - rf * 0.965f, cy - rf * 0.965f, cx + rf * 0.965f, cy + rf * 0.965f);
        stroke(r * 0.026f, 0x26FFFFFF, Paint.Cap.ROUND);
        c.drawArc(oval, 35, 110, false, p);
        c.restore();
        p.setShader(null);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        float half = Math.min(w, h) / 2f * sizeScale;
        float cx = w / 2f, cy = h / 2f;
        if (half <= 4) return;
        float r = half * 0.90f;
        int acc = accent;

        if (cache == null || cache.getWidth() != w || cache.getHeight() != h
                || cacheAccent != acc || cacheTheme != theme || cacheGlow != outerGlow
                || cacheScale != sizeScale || cacheDepth != depth3d) {
            cache = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            cacheAccent = acc;
            cacheTheme = theme;
            cacheGlow = outerGlow;
            cacheScale = sizeScale;
            cacheDepth = depth3d;
            drawStatic(new Canvas(cache), cx, cy, half);
        }
        canvas.drawBitmap(cache, 0, 0, bmp);

        float sweep = sweepFraction();
        boolean testing = !Float.isNaN(sweep);
        boolean has = !testing && !Float.isNaN(target);
        boolean hot = has && (target >= warn || alarm);
        int live = hot ? RED : acc;
        float rs = r * 0.80f;

        // тревога: пульсирующее красное кольцо по краю циферблата. Внешний «вздох» за ободком нужен,
        // чтобы в движении было видно боковым зрением, КАКОЙ из приборов сработал, не вглядываясь в цифры.
        if (alarm && alarmPulse) {
            float k = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() / 150.0);
            stroke(r * 0.085f, alpha(RED, 10 + (int) (55 * k)), Paint.Cap.BUTT);
            canvas.drawCircle(cx, cy, r * 0.955f, p);
            stroke(r * 0.10f, alpha(RED, 40 + (int) (80 * k)), Paint.Cap.BUTT);
            canvas.drawCircle(cx, cy, r * 0.84f, p);
            stroke(r * 0.03f, alpha(RED, 120 + (int) (135 * k)), Paint.Cap.BUTT);
            canvas.drawCircle(cx, cy, r * 0.885f, p);
            postInvalidateOnAnimation();
        }

        // Полоса-шлейф за стрелкой убрана: на круглом приборе значение показывают
        // сама стрелка и цифровое окно, светящаяся дуга только мешала их читать.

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
        float a = testing ? angle(min + (max - min) * sweep) : angle(has ? shown : min);
        if (testing) postInvalidateOnAnimation();
        path.reset();
        path.moveTo(cx + rs * 1.0f, cy);
        path.lineTo(cx + r * 0.12f, cy - r * 0.026f);
        path.lineTo(cx - r * 0.22f, cy - r * 0.036f);
        path.lineTo(cx - r * 0.22f, cy + r * 0.036f);
        path.lineTo(cx + r * 0.12f, cy + r * 0.026f);
        path.close();
        // тень стрелки: при объёме она длиннее и мягче — стрелка «висит» над циферблатом
        if (depth3d) {
            for (int i = 3; i >= 1; i--) {
                canvas.save();
                canvas.translate(r * 0.012f * i, r * 0.020f * i);
                canvas.rotate(a, cx, cy);
                fill((0x30 - i * 0x08) << 24);
                canvas.drawPath(path, p);
                canvas.restore();
            }
        }
        canvas.save();
        canvas.translate(r * 0.018f, r * 0.03f);
        canvas.rotate(a, cx, cy);
        fill(0x88000000);
        canvas.drawPath(path, p);
        canvas.restore();
        canvas.save();
        canvas.rotate(a, cx, cy);
        boolean lit = has || testing;
        int nc = lit ? live : 0xFF4A2020;
        if (lit) {
            stroke(r * 0.085f, alpha(nc, 26), Paint.Cap.ROUND);
            canvas.drawPath(path, p);
            stroke(r * 0.040f, alpha(nc, 70), Paint.Cap.ROUND);
            canvas.drawPath(path, p);
        }
        fill(nc);
        canvas.drawPath(path, p);
        if (lit) {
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
        // блик на ступице — там, откуда падает свет
        if (depth3d) {
            fill(0x8CFFFFFF);
            canvas.drawCircle(cx - r * 0.042f, cy - r * 0.050f, r * 0.020f, p);
        }

        // плавное движение стрелки к новому значению.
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
            if (moving) postInvalidateOnAnimation();
        }
    }
}
