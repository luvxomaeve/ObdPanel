package ru.obdpanel;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Отдельное приложение «Мануалы» — свой значок в меню Android, запускается независимо от приборов.
 * Нужно ровно для гаража: включил зажигание, открыл мануал, нашёл момент затяжки, закрыл.
 * <p>
 * Сам сервисный мануал (115 МБ) внутрь программы не кладётся — он лежит на флешке, а приложение
 * показывает список PDF из выбранной папки. Встроенным идёт только маленький справочник по
 * распиновке ЭБУ, чтобы просмотрщик работал сразу, без настройки.
 */
public class ManualsActivity extends Activity {
    private static final int REQ_FOLDER = 7701;
    private static final String PREFS = "manuals";
    private static final String KEY_TREE = "manuals_tree_uri";

    private SharedPreferences prefs;
    private LinearLayout list;

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        // мануалы запускаются отдельно от приборов, поэтому журнал и перехват падений включаем и
        // здесь — иначе сбой в читалке нигде не отметится
        ActLog.init(this, BuildConfig.VERSION_NAME, "OBD Мануалы " + BuildConfig.VERSION_NAME + ", "
                + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                + ", Android " + android.os.Build.VERSION.RELEASE);
        ActLog.installCrashHandler();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0B0E12);

        TextView title = new TextView(this);
        title.setText("Мануалы");
        title.setTextColor(0xFFE6ECF2);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        title.setPadding(dp(18), dp(14), dp(18), dp(4));
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("Сервисный мануал весит больше сотни мегабайт, поэтому он лежит на флешке, "
                + "а не внутри программы. Укажите папку с PDF — список соберётся сам.");
        hint.setTextColor(0xFF8C959D);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hint.setPadding(dp(18), 0, dp(18), dp(10));
        root.addView(hint);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(14), 0, dp(14), dp(14));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        rebuild();
    }

    private void rebuild() {
        list.removeAllViews();

        list.addView(button("📁  Выбрать папку с мануалами", 0xFF1E2A36, v -> pickFolder()));

        // встроенный справочник — чтобы было что открыть сразу после установки
        list.addView(card("Распиновка ЭБУ Subaru (MY06–07)",
                "Встроен в программу · справочник по контактам разъёмов ЭБУ",
                v -> {
                    Intent i = new Intent(this, PdfViewActivity.class);
                    i.putExtra(PdfViewActivity.EXTRA_ASSET, "manuals/ecu-pinout-my06-07.pdf");
                    i.putExtra(PdfViewActivity.EXTRA_TITLE, "Распиновка ЭБУ Subaru (MY06–07)");
                    i.putExtra(PdfViewActivity.EXTRA_KEY, "builtin-pinout");
                    startActivity(i);
                }));

        String tree = prefs.getString(KEY_TREE, null);
        if (tree == null) {
            list.addView(note("Папка не выбрана. Положите PDF-мануалы на флешку, нажмите кнопку "
                    + "выше и укажите папку — они появятся здесь."));
            return;
        }
        List<String[]> files = scanFolder(tree);
        if (files.isEmpty()) {
            list.addView(note("В выбранной папке PDF-файлов не нашлось. Проверьте, что мануал "
                    + "лежит именно там, или выберите другую папку."));
            return;
        }
        for (String[] f : files) {
            final String uri = f[0], name = f[1], size = f[2];
            list.addView(card(name, size + " · с флешки", v -> {
                Intent i = new Intent(this, PdfViewActivity.class);
                i.putExtra(PdfViewActivity.EXTRA_URI, uri);
                i.putExtra(PdfViewActivity.EXTRA_TITLE, name);
                i.putExtra(PdfViewActivity.EXTRA_KEY, name);
                startActivity(i);
            }));
        }
    }

    /** Список PDF в выбранной папке: имя, размер и uri для открытия. */
    private List<String[]> scanFolder(String treeStr) {
        List<String[]> out = new ArrayList<>();
        try {
            Uri tree = Uri.parse(treeStr);
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree));
            try (Cursor c = getContentResolver().query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    String name = c.getString(1);
                    if (name == null || !name.toLowerCase().endsWith(".pdf")) continue;
                    Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0));
                    long sz = c.isNull(2) ? 0 : c.getLong(2);
                    out.add(new String[]{doc.toString(), name, human(sz)});
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось прочитать папку", Toast.LENGTH_LONG).show();
        }
        Collections.sort(out, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return out;
    }

    private static String human(long bytes) {
        if (bytes <= 0) return "размер неизвестен";
        if (bytes > 1048576L) return String.format(java.util.Locale.US, "%.0f МБ", bytes / 1048576.0);
        return String.format(java.util.Locale.US, "%.0f КБ", bytes / 1024.0);
    }

    private void pickFolder() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER);
        } catch (Exception e) {
            Toast.makeText(this, "Эта магнитола не умеет выбирать папку", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FOLDER && res == RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            prefs.edit().putString(KEY_TREE, tree.toString()).apply();
            rebuild();
        }
    }

    private View card(String name, String sub, View.OnClickListener l) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF161D24);
        bg.setStroke(dp(1), 0xFF2A323A);
        bg.setCornerRadius(dp(10));
        box.setBackground(bg);
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextColor(0xFFE6ECF2);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setMaxLines(2);
        box.addView(t);
        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(0xFF8C959D);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        s.setPadding(0, dp(4), 0, 0);
        box.addView(s);
        box.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, 0);
        box.setLayoutParams(lp);
        return box;
    }

    private View button(String text, int color, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFFE6ECF2);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setStroke(dp(1), 0xFF4D9BFF);
        bg.setCornerRadius(dp(10));
        t.setBackground(bg);
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(4));
        t.setLayoutParams(lp);
        return t;
    }

    private View note(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFF7C8894);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setPadding(dp(4), dp(12), dp(4), 0);
        return t;
    }

    @Override
    protected void onResume() {
        super.onResume();
        rebuild();
    }
}
