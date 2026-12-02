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

/** Круглый стрелочный прибор: шкала с делениями, красная зона, стрелка и цифровое значение. */
public class NeedleGauge extends View {
    private static final float START = 135f, SWEEP = 270f;

    private final Paint bezel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint face = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint needle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hub = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final Path needlePath = new Path();

    private String label = "", unit = "";
    private float min = 0, max = 100, major = 10, warn = Float.MAX_VALUE, labelDiv = 1;
    private int minor = 5, decimals = 0, labelDecimals = 0;
    private int color = 0xFF29B6F6;
    private float target = Float.NaN, shown = Float.NaN;

    public NeedleGauge(Context c) {
        super(c);
        tick.setStrokeCap(Paint.Cap.ROUND);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.BUTT);
        text.setTextAlign(Paint.Align.CENTER);
        needle.setStyle(Paint.Style.FILL);
        needle.setColor(0xFFFF5A1F);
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
                          float labelDiv, int labelDecimals, int decimals, float warn, int color) {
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
        this.color = color;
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
        float r = Math.min(w, h) / 2f * 0.95f;
        float cx = w / 2f, cy = h / 2f;
        if (r <= 0) return;
        bezel.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r, 0xFF5A646E, 0xFF14181C, Shader.TileMode.CLAMP));
        face.setShader(new RadialGradient(cx, cy - r * 0.2f, r * 1.2f, 0xFF232B33, 0xFF07090B, Shader.TileMode.CLAMP));
        hub.setShader(new RadialGradient(cx - r * 0.02f, cy - r * 0.02f, r * 0.1f, 0xFF6B7682, 0xFF15191D, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float r = Math.min(w, h) / 2f * 0.95f;
        float cx = w / 2f, cy = h / 2f;
        if (r <= 0) return;

        canvas.drawCircle(cx, cy, r, bezel);
        canvas.drawCircle(cx, cy, r * 0.955f, face);

        float rs = r * 0.87f; // радиус шкалы
        boolean has = !Float.isNaN(target);

        // красная зона
        if (warn < max) {
            arc.setStrokeWidth(r * 0.035f);
            arc.setColor(0xFFE53935);
            float rr = rs - r * 0.0175f;
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
            float a = angle(Math.max(warn, min));
            canvas.drawArc(oval, a, START + SWEEP - a, false, arc);
        }

        // светящаяся дуга от начала шкалы до текущего значения
        if (has) {
            arc.setStrokeWidth(r * 0.022f);
            arc.setColor(target >= warn ? 0xFFFF5252 : color);
            float ra = r * 0.925f;
            oval.set(cx - ra, cy - ra, cx + ra, cy + ra);
            float sw = angle(shown) - START;
            if (sw > 0.3f) canvas.drawArc(oval, START, sw, false, arc);
        }

        // деления и числа
        int nMajor = Math.max(1, Math.round((max - min) / major));
        int total = nMajor * minor;
        text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        text.setTextSize(r * 0.115f);
        for (int i = 0; i <= total; i++) {
            float v = min + i * major / minor;
            double a = Math.toRadians(angle(v));
            float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
            boolean big = i % minor == 0;
            float len = big ? r * 0.10f : r * 0.05f;
            tick.setStrokeWidth(big ? r * 0.02f : r * 0.01f);
            tick.setColor(v >= warn ? 0xFFFF6E6E : big ? 0xFFFFFFFF : 0xFF8A97A3);
            canvas.drawLine(cx + cos * rs, cy + sin * rs, cx + cos * (rs - len), cy + sin * (rs - len), tick);
            if (big) {
                float rt = rs - r * 0.21f;
                text.setColor(v >= warn ? 0xFFFF6E6E : 0xFFE6EDF3);
                String s = String.format(Locale.US, "%." + labelDecimals + "f", v / labelDiv);
                canvas.drawText(s, cx + cos * rt, cy + sin * rt + r * 0.04f, text);
            }
        }

        // подпись прибора
        text.setTypeface(Typeface.DEFAULT);
        text.setColor(0xFF90A4AE);
        text.setTextSize(r * 0.105f);
        canvas.drawText(label, cx, cy - r * 0.26f, text);

        // цифровое значение в свободном секторе снизу
        text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        text.setColor(has && target >= warn ? 0xFFFF5252 : 0xFFFFFFFF);
        text.setTextSize(r * 0.21f);
        canvas.drawText(has ? String.format(Locale.US, "%." + decimals + "f", target) : "—", cx, cy + r * 0.66f, text);
        text.setTypeface(Typeface.DEFAULT);
        text.setColor(0xFF90A4AE);
        text.setTextSize(r * 0.09f);
        canvas.drawText(unit, cx, cy + r * 0.79f, text);

        // стрелка
        float a = angle(has ? shown : min);
        canvas.save();
        canvas.rotate(a, cx, cy);
        needlePath.reset();
        needlePath.moveTo(cx + rs * 0.97f, cy);
        needlePath.lineTo(cx, cy - r * 0.028f);
        needlePath.lineTo(cx - r * 0.16f, cy - r * 0.018f);
        needlePath.lineTo(cx - r * 0.16f, cy + r * 0.018f);
        needlePath.lineTo(cx, cy + r * 0.028f);
        needlePath.close();
        needle.setAlpha(has ? 255 : 110);
        canvas.drawPath(needlePath, needle);
        canvas.restore();
        canvas.drawCircle(cx, cy, r * 0.085f, hub);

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
