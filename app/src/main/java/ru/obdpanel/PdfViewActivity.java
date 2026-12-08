package ru.obdpanel;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Просмотр PDF-мануала на весь экран. Рисует штатный PdfRenderer (тот же движок, что в Chrome),
 * поэтому никаких сторонних библиотек и интернета не нужно.
 * <p>
 * Слева — лента страниц-миниатюр вокруг текущей (всю книгу на 4000 страниц в ленту класть нельзя,
 * магнитола этого не переживёт), справа — ползунок для быстрого перехода по всему документу.
 * Страница, на которой закрыли документ, запоминается: при ремонте возвращаешься туда же.
 */
public class PdfViewActivity extends Activity {
    public static final String EXTRA_ASSET = "asset";
    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_KEY = "key";

    private static final int THUMBS_AROUND = 12;

    private ParcelFileDescriptor pfd;
    private PdfRenderer renderer;
    private int pageCount, current;
    private String docKey = "";
    private SharedPreferences prefs;

    private PageView pageView;
    private LinearLayout thumbRow;
    private ScrollView thumbScroll;
    private TextView pageLabel;
    private VerticalSlider slider;

    private HandlerThread renderThread;
    private Handler renderHandler;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private LruCache<Integer, Bitmap> thumbs;
    private int thumbW, pageTargetW;

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("manuals", MODE_PRIVATE);

        String title = getIntent().getStringExtra(EXTRA_TITLE);
        if (title == null) title = "Мануал";
        docKey = getIntent().getStringExtra(EXTRA_KEY);
        if (docKey == null) docKey = title;

        thumbW = dp(104);
        pageTargetW = Math.min(2200, (int) (getResources().getDisplayMetrics().widthPixels * 1.6f));
        thumbs = new LruCache<Integer, Bitmap>(60) {
            @Override
            protected int sizeOf(Integer key, Bitmap value) {
                return 1;
            }
        };

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0B0E12);

        root.addView(buildTopBar(title), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        // лента миниатюр слева
        thumbScroll = new ScrollView(this);
        thumbScroll.setVerticalScrollBarEnabled(false);
        thumbRow = new LinearLayout(this);
        thumbRow.setOrientation(LinearLayout.VERTICAL);
        thumbRow.setPadding(dp(6), dp(6), dp(6), dp(6));
        thumbScroll.addView(thumbRow);
        thumbScroll.setBackgroundColor(0xFF11161C);
        body.addView(thumbScroll, new LinearLayout.LayoutParams(thumbW + dp(16),
                LinearLayout.LayoutParams.MATCH_PARENT));

        // сама страница
        pageView = new PageView(this);
        pageView.setBackgroundColor(0xFF15191E);
        body.addView(pageView, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        // ползунок страниц справа
        slider = new VerticalSlider(this);
        slider.listener = p -> showPage(p, true);
        body.addView(slider, new LinearLayout.LayoutParams(dp(54),
                LinearLayout.LayoutParams.MATCH_PARENT));

        root.addView(body, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                0, 1f));
        setContentView(root);

        renderThread = new HandlerThread("pdf");
        renderThread.start();
        renderHandler = new Handler(renderThread.getLooper());

        if (!open()) {
            Toast.makeText(this, "Не удалось открыть этот файл как PDF", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        current = Math.min(Math.max(prefs.getInt("page_" + docKey, 0), 0), pageCount - 1);
        slider.setRange(pageCount);
        showPage(current, false);
    }

    private View buildTopBar(String title) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFF161D24);
        bar.setPadding(dp(10), dp(6), dp(10), dp(6));

        TextView name = new TextView(this);
        name.setText(title);
        name.setTextColor(0xFFE6ECF2);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        name.setMaxLines(1);
        bar.addView(name, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        bar.addView(barButton("◀", v -> showPage(current - 1, true)));
        pageLabel = new TextView(this);
        pageLabel.setTextColor(0xFFB8C2CC);
        pageLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        pageLabel.setGravity(Gravity.CENTER);
        pageLabel.setPadding(dp(10), 0, dp(10), 0);
        pageLabel.setOnClickListener(v -> askPage());
        bar.addView(pageLabel);
        bar.addView(barButton("▶", v -> showPage(current + 1, true)));
        bar.addView(barButton("1:1", v -> pageView.reset()));
        bar.addView(barButton("Свернуть", v -> moveTaskToBack(true)));
        bar.addView(barButton("Закрыть", v -> finish()));
        return bar;
    }

    private TextView barButton(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFFE6ECF2);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1A2027);
        bg.setStroke(dp(1), 0xFF3A4249);
        bg.setCornerRadius(dp(8));
        t.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(5), 0, 0, 0);
        t.setLayoutParams(lp);
        t.setOnClickListener(l);
        return t;
    }

    /** Переход на страницу по номеру — в толстой книге листать ползунком долго. */
    private void askPage() {
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setHint("1 … " + pageCount);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Перейти к странице")
                .setView(in)
                .setPositiveButton("Перейти", (d, w) -> {
                    try {
                        showPage(Integer.parseInt(in.getText().toString().trim()) - 1, true);
                    } catch (NumberFormatException ignored) {
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private boolean open() {
        try {
            String asset = getIntent().getStringExtra(EXTRA_ASSET);
            if (asset != null) {
                // PdfRenderer умеет читать только файл, поэтому встроенный мануал один раз
                // распаковываем в кэш приложения
                File f = new File(getCacheDir(), asset.replace('/', '_'));
                if (!f.exists() || f.length() == 0) {
                    try (InputStream is = getAssets().open(asset);
                         OutputStream os = new FileOutputStream(f)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                    }
                }
                pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            } else {
                String uri = getIntent().getStringExtra(EXTRA_URI);
                if (uri == null) return false;
                pfd = getContentResolver().openFileDescriptor(Uri.parse(uri), "r");
            }
            if (pfd == null) return false;
            renderer = new PdfRenderer(pfd);
            pageCount = renderer.getPageCount();
            return pageCount > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private void showPage(int index, boolean resetZoom) {
        if (renderer == null) return;
        final int p = Math.min(Math.max(index, 0), pageCount - 1);
        current = p;
        pageLabel.setText((p + 1) + " / " + pageCount);
        slider.setValue(p);
        if (resetZoom) pageView.reset();
        buildThumbs();
        renderHandler.post(() -> {
            final Bitmap bmp = render(p, pageTargetW);
            ui.post(() -> {
                if (bmp != null && current == p) pageView.setBitmap(bmp);
            });
        });
    }

    /** Рендер страницы. Все обращения к PdfRenderer только из одного потока — он не потокобезопасен. */
    private Bitmap render(int index, int width) {
        try {
            synchronized (this) {
                if (renderer == null) return null;
                PdfRenderer.Page page = renderer.openPage(index);
                int w = width;
                int h = Math.max(1, (int) ((long) w * page.getHeight() / page.getWidth()));
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                page.close();
                return bmp;
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** Лента миниатюр: только окно вокруг текущей страницы, иначе на толстой книге кончится память. */
    private void buildThumbs() {
        int from = Math.max(0, current - THUMBS_AROUND);
        int to = Math.min(pageCount - 1, current + THUMBS_AROUND);
        thumbRow.removeAllViews();
        for (int i = from; i <= to; i++) {
            final int p = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(dp(3), dp(3), dp(3), dp(6));
            if (p == current) {
                GradientDrawable sel = new GradientDrawable();
                sel.setColor(0xFF1E2A36);
                sel.setStroke(dp(2), 0xFF4D9BFF);
                sel.setCornerRadius(dp(6));
                cell.setBackground(sel);
            }
            final ImageView iv = new ImageView(this);
            iv.setBackgroundColor(0xFF20262D);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            cell.addView(iv, new LinearLayout.LayoutParams(thumbW, (int) (thumbW * 1.35f)));
            TextView num = new TextView(this);
            num.setText(String.valueOf(p + 1));
            num.setTextColor(p == current ? 0xFF9ECBFF : 0xFF8C959D);
            num.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            cell.addView(num);
            cell.setOnClickListener(v -> showPage(p, true));
            thumbRow.addView(cell);

            Bitmap cached = thumbs.get(p);
            if (cached != null) {
                iv.setImageBitmap(cached);
            } else {
                renderHandler.post(() -> {
                    final Bitmap bmp = render(p, thumbW);
                    if (bmp == null) return;
                    thumbs.put(p, bmp);
                    ui.post(() -> iv.setImageBitmap(bmp));
                });
            }
        }
        thumbScroll.post(() -> {
            int offset = (current - from) * (int) (thumbW * 1.35f + dp(24));
            thumbScroll.scrollTo(0, Math.max(0, offset - thumbScroll.getHeight() / 3));
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        prefs.edit().putInt("page_" + docKey, current).apply();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        synchronized (this) {
            try {
                if (renderer != null) renderer.close();
            } catch (Exception ignored) {
            }
            renderer = null;
            try {
                if (pfd != null) pfd.close();
            } catch (Exception ignored) {
            }
        }
        if (renderThread != null) renderThread.quit();
    }

    /** Страница с масштабированием двумя пальцами и перетаскиванием; листание свайпом без зума. */
    private class PageView extends View {
        private Bitmap bmp;
        private final Matrix m = new Matrix();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private float scale = 1f, minScale = 1f, tx, ty;
        private final ScaleGestureDetector scaleDet;
        private final GestureDetector gest;

        PageView(Context c) {
            super(c);
            scaleDet = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector det) {
                    float k = det.getScaleFactor();
                    float ns = Math.min(Math.max(scale * k, minScale), minScale * 6f);
                    float fx = det.getFocusX(), fy = det.getFocusY();
                    tx = fx - (fx - tx) * (ns / scale);
                    ty = fy - (fy - ty) * (ns / scale);
                    scale = ns;
                    clamp();
                    invalidate();
                    return true;
                }
            });
            gest = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                    tx -= dx;
                    ty -= dy;
                    clamp();
                    invalidate();
                    return true;
                }

                @Override
                public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                    // листание свайпом — только когда страница не увеличена
                    if (scale <= minScale * 1.05f && Math.abs(vx) > Math.abs(vy) * 1.5f) {
                        showPage(current + (vx < 0 ? 1 : -1), true);
                        return true;
                    }
                    return false;
                }

                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    if (scale > minScale * 1.05f) reset();
                    else {
                        scale = minScale * 2.5f;
                        tx = getWidth() / 2f - (e.getX() - tx) * 2.5f;
                        ty = getHeight() / 2f - (e.getY() - ty) * 2.5f;
                        clamp();
                        invalidate();
                    }
                    return true;
                }
            });
        }

        void setBitmap(Bitmap b) {
            bmp = b;
            fit();
            invalidate();
        }

        void reset() {
            fit();
            invalidate();
        }

        private void fit() {
            if (bmp == null || getWidth() == 0) return;
            minScale = Math.min(getWidth() / (float) bmp.getWidth(),
                    getHeight() / (float) bmp.getHeight());
            scale = minScale;
            tx = (getWidth() - bmp.getWidth() * scale) / 2f;
            ty = (getHeight() - bmp.getHeight() * scale) / 2f;
        }

        private void clamp() {
            if (bmp == null) return;
            float w = bmp.getWidth() * scale, h = bmp.getHeight() * scale;
            if (w <= getWidth()) tx = (getWidth() - w) / 2f;
            else tx = Math.min(0, Math.max(tx, getWidth() - w));
            if (h <= getHeight()) ty = (getHeight() - h) / 2f;
            else ty = Math.min(0, Math.max(ty, getHeight() - h));
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            fit();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            scaleDet.onTouchEvent(e);
            gest.onTouchEvent(e);
            return true;
        }

        @Override
        protected void onDraw(Canvas c) {
            if (bmp == null) return;
            m.reset();
            m.postScale(scale, scale);
            m.postTranslate(tx, ty);
            c.drawBitmap(bmp, m, paint);
        }
    }

    /** Интерфейс объявлен здесь, а не внутри ползунка: во вложенном классе это запрещено. */
    private interface PageListener {
        void onPage(int page);
    }

    /** Вертикальный ползунок страниц: тянешь — номер меняется, отпустил — страница открылась. */
    private class VerticalSlider extends View {
        PageListener listener;
        private int max = 1, value;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean dragging;

        VerticalSlider(Context c) {
            super(c);
            setBackgroundColor(0xFF11161C);
        }

        void setRange(int count) {
            max = Math.max(1, count);
            invalidate();
        }

        void setValue(int v) {
            value = v;
            if (!dragging) invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float top = dp(18), bottom = getHeight() - dp(18);
            float f = (e.getY() - top) / Math.max(1f, bottom - top);
            int page = Math.min(max - 1, Math.max(0, Math.round(f * (max - 1))));
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_MOVE:
                    dragging = true;
                    value = page;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    value = page;
                    invalidate();
                    if (listener != null) listener.onPage(page);
                    return true;
                default:
                    return true;
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, top = dp(18), bottom = getHeight() - dp(18);
            p.setColor(0xFF2A323A);
            c.drawRoundRect(new RectF(cx - dp(3), top, cx + dp(3), bottom), dp(3), dp(3), p);
            float y = top + (bottom - top) * (max > 1 ? value / (float) (max - 1) : 0);
            p.setColor(0xFF4D9BFF);
            c.drawRoundRect(new RectF(cx - dp(3), top, cx + dp(3), y), dp(3), dp(3), p);
            p.setColor(0xFFE6ECF2);
            c.drawCircle(cx, y, dp(11), p);
            if (dragging) {
                p.setColor(0xCC0B0E12);
                float w = dp(74);
                c.drawRoundRect(new RectF(cx - w, y - dp(18), cx - dp(14), y + dp(18)), dp(8), dp(8), p);
                p.setColor(0xFFE6ECF2);
                p.setTextSize(dp(16));
                p.setTextAlign(Paint.Align.CENTER);
                c.drawText((value + 1) + " / " + max, cx - w / 2 - dp(7), y + dp(6), p);
            }
        }
    }
}
