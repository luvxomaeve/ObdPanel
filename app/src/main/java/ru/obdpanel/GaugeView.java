package ru.obdpanel;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import java.util.Locale;

/** Круглый прибор (тахометр / спидометр). */
public class GaugeView extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final String label, unit;
    private final float max, warn;
    private final int color;
    private float value = Float.NaN;

    public GaugeView(Context c, String label, String unit, float max, float warn, int color) {
        super(c);
        this.label = label;
        this.unit = unit;
        this.max = max;
        this.warn = warn;
        this.color = color;
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeCap(Paint.Cap.ROUND);
        track.setColor(0xFF263238);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.ROUND);
        text.setTextAlign(Paint.Align.CENTER);
    }

    public void setValue(float v) {
        value = v;
        invalidate();
    }

    public void clear() {
        value = Float.NaN;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float r = Math.min(w / 2f, h / 1.85f) * 0.9f;
        float stroke = r * 0.11f;
        float cx = w / 2f, cy = h / 2f + r * 0.08f;
        track.setStrokeWidth(stroke);
        arc.setStrokeWidth(stroke);
        oval.set(cx - r, cy - r, cx + r, cy + r);
        canvas.drawArc(oval, 135, 270, false, track);

        boolean has = !Float.isNaN(value);
        if (has) {
            float frac = Math.max(0f, Math.min(1f, value / max));
            arc.setColor(value >= warn ? 0xFFFF5252 : color);
            if (frac > 0.002f) canvas.drawArc(oval, 135, 270 * frac, false, arc);
        }

        text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        text.setColor(0xFFFFFFFF);
        text.setTextSize(r * 0.52f);
        canvas.drawText(has ? String.format(Locale.US, "%.0f", value) : "—", cx, cy + r * 0.16f, text);

        text.setTypeface(Typeface.DEFAULT);
        text.setColor(0xFF90A4AE);
        text.setTextSize(r * 0.16f);
        canvas.drawText(unit, cx, cy + r * 0.42f, text);
        text.setTextSize(r * 0.18f);
        canvas.drawText(label, cx, cy + r * 0.86f, text);
    }
}
