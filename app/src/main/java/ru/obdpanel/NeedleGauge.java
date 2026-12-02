package ru.obdpanel;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import java.util.Locale;

/**
 * Круглый стрелочный прибор в строгом спортивном стиле: чёрный циферблат, белая шкала,
 * светящаяся красная стрелка, светящаяся дуга значения и цифровое окно внизу.
 */
public class NeedleGauge extends View {
    private static final float START = 135f, SWEEP = 270f;
    private static final int RED = 0xFFFF3B30;
    private static final int ICE = 0xFFDCEBFF;

    private final Paint bezel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint face = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint needle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hub = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final RectF box = new RectF();
    private final Path needlePath = new Path();
    private final Typeface numbers = Typeface.create("sans-serif-condensed", Typeface.BOLD);
    private final Typeface captions = Typeface.create("sans-serif-condensed", Typeface.NORMAL);

    private String label = "", unit = "";
    private float min = 0, max = 100, major = 10, warn = Float.MAX_VALUE, labelDiv = 1;
    private int minor = 5, decimals = 0, labelDecimals = 0;
    private float target = Float.NaN, shown = Float.NaN;

    public NeedleGauge(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE);
        tick.setStrokeCap(Paint.Cap.BUTT);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.ROUND);
        text.setTextAlign(Paint.Align.CENTER);
        needle.setStrokeJoin(Paint.Join.ROUND);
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
        invalidate();
    }

    public void setValue(float v) {
        target = v;
        if (Float.isNaN(shown)) shown = Math.max(min, Math.min(max, v));
        invalidate();
    }

    public void clear() {
        target = Float.NaN;
        shown = Float.NaN;
        invalidate();
    }

    private float angle(float v) {
        float f = (Math.max(min, Math.min(max, v)) - min) / (max - min);
        return START + SWEEP * f;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        float r = Math.min(w, h) / 2f * 0.96f;
        float cx = w / 2f, cy = h / 2f;
        if (r <= 0) return;
        bezel.setShader(new LinearGradient(cx, cy - r, cx, cy + r,
                new int[]{0xFF4A525A, 0xFF16191D, 0xFF2B3138}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        face.setShader(new RadialGradient(cx, cy, r, new int[]{0xFF14181D, 0xFF0A0C0F, 0xFF050607},
                new float[]{0f, 0.7f, 1f}, Shader.TileMode.CLAMP));
        hub.setShader(new RadialGradient(cx - r * 0.02f, cy - r * 0.03f, r * 0.12f, 0xFF3A4149, 0xFF0B0D10,
                Shader.TileMode.CLAMP));
    }

    private static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | (a << 24);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float r = Math.min(w, h) / 2f * 0.96f;
        float cx = w / 2f, cy = h / 2f;
        if (r <= 0) return;
        boolean has = !Float.isNaN(target);
        boolean hot = has && target >= warn;

        // корпус и циферблат
        canvas.drawCircle(cx, cy, r, bezel);
        canvas.drawCircle(cx, cy, r * 0.965f, face);
        line.setColor(0xFF000000);
        line.setStrokeWidth(r * 0.012f);
        canvas.drawCircle(cx, cy, r * 0.965f, line);

        // направляющая дуги значения
        float ra = r * 0.915f;
        oval.set(cx - ra, cy - ra, cx + ra, cy + ra);
        arc.setStrokeWidth(r * 0.014f);
        arc.setColor(0xFF1C2228);
        canvas.drawArc(oval, START, SWEEP, false, arc);

        // светящаяся дуга значения: три слоя от широкого прозрачного к узкому яркому
        if (has) {
            float sw = angle(shown) - START;
            if (sw > 0.3f) {
                int c = hot ? RED : ICE;
                arc.setStrokeWidth(r * 0.060f);
                arc.setColor(alpha(c, 26));
                canvas.drawArc(oval, START, sw, false, arc);
                arc.setStrokeWidth(r * 0.034f);
                arc.setColor(alpha(c, 60));
                canvas.drawArc(oval, START, sw, false, arc);
                arc.setStrokeWidth(r * 0.014f);
                arc.setColor(c);
                canvas.drawArc(oval, START, sw, false, arc);
            }
        }

        // шкала
        float rs = r * 0.855f;
        int nMajor = Math.max(1, Math.round((max - min) / major));
        int total = nMajor * minor;
        text.setTypeface(numbers);
        text.setTextSize(r * 0.125f);
        for (int i = 0; i <= total; i++) {
            float v = min + i * major / minor;
            boolean red = v >= warn - 0.0001f;
            double a = Math.toRadians(angle(v));
            float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
            boolean big = i % minor == 0;
            boolean mid = !big && minor % 2 == 0 && i % (minor / 2) == 0;
            float len = big ? r * 0.105f : mid ? r * 0.07f : r * 0.045f;
            tick.setStrokeWidth(big ? r * 0.022f : r * 0.009f);
            tick.setColor(red ? RED : big ? 0xFFFFFFFF : 0xFF7C8894);
            canvas.drawLine(cx + cos * rs, cy + sin * rs, cx + cos * (rs - len), cy + sin * (rs - len), tick);
            if (big) {
                float rt = rs - r * 0.235f;
                text.setColor(red ? RED : 0xFFF2F5F8);
                String s = String.format(Locale.US, "%." + labelDecimals + "f", v / labelDiv);
                canvas.drawText(s, cx + cos * rt, cy + sin * rt + r * 0.044f, text);
            }
        }
        // красная зона — тонкая дуга по краю шкалы
        if (warn < max) {
            arc.setStrokeCap(Paint.Cap.BUTT);
            arc.setStrokeWidth(r * 0.02f);
            arc.setColor(RED);
            float rr = rs - r * 0.01f;
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
            float a = angle(Math.max(warn, min));
            canvas.drawArc(oval, a, START + SWEEP - a, false, arc);
            arc.setStrokeCap(Paint.Cap.ROUND);
        }

        // название прибора
        text.setTypeface(captions);
        text.setColor(0xFF7C8894);
        text.setTextSize(r * 0.095f);
        canvas.drawText(label, cx, cy - r * 0.30f, text);

        // цифровое окно
        float bw = r * 0.33f, bh = r * 0.125f, by = cy + r * 0.585f;
        box.set(cx - bw, by - bh, cx + bw, by + bh);
        fill.setColor(0xFF06080A);
        canvas.drawRoundRect(box, r * 0.04f, r * 0.04f, fill);
        line.setColor(hot ? RED : 0xFF232A31);
        line.setStrokeWidth(r * 0.008f);
        canvas.drawRoundRect(box, r * 0.04f, r * 0.04f, line);
        text.setTypeface(numbers);
        text.setColor(hot ? RED : 0xFFFFFFFF);
        text.setTextSize(r * 0.21f);
        canvas.drawText(has ? String.format(Locale.US, "%." + decimals + "f", target) : "– –", cx, by + r * 0.073f, text);
        text.setTypeface(captions);
        text.setColor(0xFF7C8894);
        text.setTextSize(r * 0.085f);
        canvas.drawText(unit, cx, by + bh + r * 0.10f, text);

        // стрелка со свечением
        canvas.save();
        canvas.rotate(angle(has ? shown : min), cx, cy);
        needlePath.reset();
        needlePath.moveTo(cx + rs * 0.985f, cy);
        needlePath.lineTo(cx + r * 0.10f, cy - r * 0.022f);
        needlePath.lineTo(cx - r * 0.20f, cy - r * 0.030f);
        needlePath.lineTo(cx - r * 0.20f, cy + r * 0.030f);
        needlePath.lineTo(cx + r * 0.10f, cy + r * 0.022f);
        needlePath.close();
        if (has) {
            needle.setStyle(Paint.Style.STROKE);
            needle.setStrokeWidth(r * 0.055f);
            needle.setColor(alpha(RED, 28));
            canvas.drawPath(needlePath, needle);
            needle.setStrokeWidth(r * 0.026f);
            needle.setColor(alpha(RED, 70));
            canvas.drawPath(needlePath, needle);
        }
        needle.setStyle(Paint.Style.FILL);
        needle.setColor(has ? RED : 0xFF5A2320);
        canvas.drawPath(needlePath, needle);
        canvas.restore();

        // ступица
        canvas.drawCircle(cx, cy, r * 0.105f, hub);
        line.setColor(0xFF000000);
        line.setStrokeWidth(r * 0.01f);
        canvas.drawCircle(cx, cy, r * 0.105f, line);
        line.setColor(has ? RED : 0xFF5A2320);
        line.setStrokeWidth(r * 0.008f);
        canvas.drawCircle(cx, cy, r * 0.05f, line);

        // плавное движение стрелки к новому значению
        if (has) {
            float goal = Math.max(min, Math.min(max, target));
            float d = goal - shown;
            if (Math.abs(d) > (max - min) * 0.0015f) {
                shown += d * 0.22f;
                postInvalidateOnAnimation();
            } else {
                shown = goal;
            }
        }
    }
}
