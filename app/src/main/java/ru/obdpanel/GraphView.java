package ru.obdpanel;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import java.util.Locale;

/** График одного параметра во времени: светящаяся линия, заливка, сетка, границы критических значений. */
public class GraphView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path line = new Path();
    private final Path area = new Path();
    private final RectF box = new RectF();
    private final Typeface numbers = Typeface.create("sans-serif-condensed", Typeface.BOLD);
    private final Typeface captions = Typeface.create("sans-serif-condensed", Typeface.NORMAL);
    private final DashPathEffect dash;

    private History.Series series;
    private Params.P param = Params.get(Ids.RPM);
    private long windowMs = 60000;
    private float hi = Float.NaN, lo = Float.NaN;
    private boolean available = true;

    public GraphView(Context c) {
        super(c);
        float d = getResources().getDisplayMetrics().density;
        dash = new DashPathEffect(new float[]{8 * d, 6 * d}, 0);
    }

    public void bind(Params.P param, History.Series series, float hi, float lo, boolean available) {
        this.param = param;
        this.series = series;
        this.hi = hi;
        this.lo = lo;
        this.available = available;
        invalidate();
    }

    public void setWindow(long ms) {
        windowMs = ms;
        invalidate();
    }

    private static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | (a << 24);
    }

    private String fmt(float v, int dec) {
        return String.format(Locale.US, "%." + dec + "f", v);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float d = getResources().getDisplayMetrics().density;
        int acc = NeedleGauge.accent;
        if (w < 20 || h < 20) return;

        // панель
        box.set(d, d, w - d, h - d);
        p.setStyle(Paint.Style.FILL);
        p.setPathEffect(null);
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF141A20, 0xFF06080A, Shader.TileMode.CLAMP));
        c.drawRoundRect(box, 12 * d, 12 * d, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(d);
        p.setColor(0xFF262F38);
        c.drawRoundRect(box, 12 * d, 12 * d, p);

        float left = 46 * d, right = w - 14 * d, top = 46 * d, bottom = h - 24 * d;
        long now = System.currentTimeMillis();
        long since = now - windowMs;

        // заголовок
        text.setStyle(Paint.Style.FILL);
        text.setTypeface(captions);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTextSize(14 * d);
        text.setColor(0xFF93A0AC);
        c.drawText(param.name.toUpperCase() + (param.unit.isEmpty() ? "" : ", " + param.unit), 16 * d, 28 * d, text);

        int n = series == null ? 0 : series.size();
        int from = series == null ? 0 : series.firstSince(since);
        if (n - from < 2) {
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(15 * d);
            text.setColor(0xFF5E6A76);
            c.drawText(available ? "данные появятся после подключения" : "машина не отдаёт этот параметр",
                    w / 2, (top + bottom) / 2, text);
            return;
        }

        // диапазон по вертикали: по данным, с запасом; не уже двадцатой части шкалы прибора
        float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
        for (int i = from; i < n; i++) {
            float v = series.value(i);
            if (v < min) min = v;
            if (v > max) max = v;
        }
        float dataMin = min, dataMax = max;
        float minSpan = (param.max - param.min) * 0.05f;
        if (max - min < minSpan) {
            float mid = (max + min) / 2;
            min = mid - minSpan / 2;
            max = mid + minSpan / 2;
        }
        float padV = (max - min) * 0.12f;
        min -= padV;
        max += padV;

        // текущее значение, минимум и максимум за окно
        float last = series.value(n - 1);
        boolean alarm = (!Float.isNaN(hi) && last >= hi) || (!Float.isNaN(lo) && last <= lo);
        text.setTypeface(numbers);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTextSize(26 * d);
        text.setColor(alarm ? 0xFFFF3B30 : 0xFFFFFFFF);
        c.drawText(fmt(last, param.dec), right, 32 * d, text);
        float lastW = text.measureText(fmt(last, param.dec));
        text.setTypeface(captions);
        text.setTextSize(12 * d);
        text.setColor(0xFF7C8894);
        c.drawText("мин " + fmt(dataMin, param.dec) + "   макс " + fmt(dataMax, param.dec), right - lastW - 14 * d, 30 * d, text);

        // сетка и подписи
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(d * 0.7f);
        p.setColor(0xFF1E262E);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTextSize(11 * d);
        text.setColor(0xFF6E7A86);
        for (int g = 0; g <= 4; g++) {
            float y = bottom - (bottom - top) * g / 4f;
            c.drawLine(left, y, right, y, p);
            float gv = min + (max - min) * g / 4f;
            c.drawText(fmt(gv, max - min < 20 ? 1 : 0), left - 6 * d, y + 4 * d, text);
        }
        text.setTextAlign(Paint.Align.CENTER);
        for (int g = 0; g <= 4; g++) {
            float x = left + (right - left) * g / 4f;
            c.drawLine(x, top, x, bottom, p);
            long sec = windowMs / 1000 * (4 - g) / 4;
            String s = g == 4 ? "сейчас" : sec >= 120 ? "−" + sec / 60 + " мин" : "−" + sec + " с";
            text.setTextAlign(g == 4 ? Paint.Align.RIGHT : g == 0 ? Paint.Align.LEFT : Paint.Align.CENTER);
            c.drawText(s, x, bottom + 16 * d, text);
        }

        // линия и заливка
        line.reset();
        area.reset();
        float px = 0;
        int step = Math.max(1, (n - from) / 1500);
        boolean first = true;
        for (int i = from; i < n; i += step) {
            float x = left + (right - left) * (series.time(i) - since) / (float) windowMs;
            float y = bottom - (bottom - top) * (series.value(i) - min) / (max - min);
            if (first) {
                line.moveTo(x, y);
                area.moveTo(x, bottom);
                area.lineTo(x, y);
                first = false;
            } else {
                line.lineTo(x, y);
                area.lineTo(x, y);
            }
            px = x;
        }
        float ly = bottom - (bottom - top) * (last - min) / (max - min);
        float lx = left + (right - left) * (series.time(n - 1) - since) / (float) windowMs;
        line.lineTo(lx, ly);
        area.lineTo(lx, ly);
        area.lineTo(lx, bottom);
        area.close();
        int col = alarm ? 0xFFFF3B30 : acc;
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0, top, 0, bottom, alpha(col, 90), alpha(col, 0), Shader.TileMode.CLAMP));
        c.drawPath(area, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(7 * d);
        p.setColor(alpha(col, 40));
        c.drawPath(line, p);
        p.setStrokeWidth(4 * d);
        p.setColor(alpha(col, 90));
        c.drawPath(line, p);
        p.setStrokeWidth(2 * d);
        p.setColor(col);
        c.drawPath(line, p);

        // границы критических значений
        p.setStrokeWidth(1.5f * d);
        p.setColor(0xFFFF3B30);
        p.setPathEffect(dash);
        if (!Float.isNaN(hi) && hi > min && hi < max) {
            float y = bottom - (bottom - top) * (hi - min) / (max - min);
            c.drawLine(left, y, right, y, p);
        }
        if (!Float.isNaN(lo) && lo > min && lo < max) {
            float y = bottom - (bottom - top) * (lo - min) / (max - min);
            c.drawLine(left, y, right, y, p);
        }
        p.setPathEffect(null);

        // точка «сейчас»
        p.setStyle(Paint.Style.FILL);
        p.setColor(alpha(col, 70));
        c.drawCircle(lx, ly, 8 * d, p);
        p.setColor(0xFFFFFFFF);
        c.drawCircle(lx, ly, 3.5f * d, p);
    }
}
