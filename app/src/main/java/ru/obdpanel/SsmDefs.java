package ru.obdpanel;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Полный справочник того, что умеет отдавать ЭБУ Subaru: стандартные параметры, переключатели и
 * расширенные параметры, привязанные к конкретной прошивке.
 * <p>
 * Файл {@code romraider_ssm.json} — logger-определение RomRaider (GPL, romraider.com),
 * сконвертированное в JSON проектом Subaru SSM Dashboard. Брать таблицу оттуда, а не писать руками,
 * важно по двум причинам: в ней 245 стандартных параметров против двух десятков, которые можно
 * выписать по памяти, и в ней уже лежат биты возможностей — то есть ответ на вопрос «есть ли этот
 * параметр у данной машины» приходит от самого ЭБУ, а не из догадок про год и модель.
 * <p>
 * Три вида записей не смешиваются, потому что ведут себя по-разному:
 * <ul>
 * <li><b>Параметры</b> — числа по фиксированным адресам. Адреса одинаковы на всех Subaru этого
 *     поколения, различается только набор: какой параметр машина отдаёт, сказано битом в байтах
 *     возможностей, которые ЭБУ присылает при знакомстве.</li>
 * <li><b>Переключатели</b> — отдельные биты в байте: включён кондиционер, замкнут контур,
 *     нажат тормоз. Да/нет, а не число.</li>
 * <li><b>Расширенные</b> — читаются прямо из оперативной памяти ЭБУ, и вот у них адреса <i>свои у
 *     каждой прошивки</i>. Поэтому они отобраны по ROM ID: то, чего для этой прошивки в
 *     определении нет, не прочитать никак.</li>
 * </ul>
 */
public final class SsmDefs {
    /** Кому адресован запрос: двигатель, коробка или оба блока отдают этот параметр. */
    public static final int ECU = 1, TCU = 2;

    public static final class Def {
        public final String id, name, about, unit, expr, fmt;
        /** Биты из {@link #ECU}/{@link #TCU}. */
        public final int target;
        /** Байт и бит возможностей; −1, если у параметра его нет (тогда считаем, что есть). */
        public final int capByte, capBit;
        /** Адрес и сколько байт подряд читать. Адрес −1 у расчётных параметров. */
        public final int addr, len;
        public final boolean extended;
        /**
         * Четыре байта этого параметра — не целое число, а число с плавающей точкой по IEEE-754,
         * как их и держит ЭБУ в своей памяти. Признак записан в самом определении RomRaider; я его
         * сначала не читал, и в журнале это выглядело так: IAM = 1 065 353 216 вместо 1,0 (это и
         * есть единица, записанная плавающей точкой), базовое опережение = 1 099 386 880 вместо 17°.
         */
        public final boolean asFloat;
        /** Для расчётных: номера параметров, из которых он считается. */
        public final String[] needs;

        Def(String id, String name, String about, int target, int capByte, int capBit,
            int addr, int len, String unit, String expr, String fmt, boolean asFloat,
            boolean extended, String[] needs) {
            this.id = id;
            this.name = name;
            this.about = about;
            this.target = target;
            this.capByte = capByte;
            this.capBit = capBit;
            this.addr = addr;
            this.len = len;
            this.unit = unit;
            this.expr = expr;
            this.fmt = fmt;
            this.asFloat = asFloat;
            this.extended = extended;
            this.needs = needs;
        }

        /** Расчётный параметр: собственного адреса нет, считается из других. Пока не опрашиваем. */
        public boolean derived() {
            return addr < 0;
        }

        /** Сколько знаков после запятой показывать — берём из формата RomRaider («0.00»). */
        public int dec() {
            int dot = fmt.indexOf('.');
            return dot < 0 ? 0 : fmt.length() - dot - 1;
        }
    }

    public static final class Sw {
        public final String id, name;
        public final int addr, bit, capByte;

        Sw(String id, String name, int addr, int bit, int capByte) {
            this.id = id;
            this.name = name;
            this.addr = addr;
            this.bit = bit;
            this.capByte = capByte;
        }
    }

    /** Разобранный справочник для одной конкретной машины. */
    public static final class Pack {
        public final List<Def> params = new ArrayList<>();
        public final List<Def> extended = new ArrayList<>();
        public final List<Sw> switches = new ArrayList<>();
        /** Прошивка, под которую отобраны расширенные параметры. */
        public String romId = "";
        public String source = "";
    }

    private SsmDefs() {
    }

    /** Русское название, если переводчик до него дошёл, иначе английское из определения. */
    private static String title(JSONObject o) {
        String ru = o.optString("ru", "");
        return ru.isEmpty() ? o.optString("n", o.optString("id", "?")) : ru;
    }

    /**
     * Первая единица измерения из списка. В файле взят метрический вариант определения, поэтому
     * первой идёт та, что нужна: °C, кПа, км/ч. Остальные (°F, psi, мили) не берём.
     */
    private static String[] firstConv(JSONObject o) {
        JSONArray c = o.optJSONArray("c");
        if (c == null || c.length() == 0) return new String[]{"", "x", "0", ""};
        JSONArray first = c.optJSONArray(0);
        if (first == null) return new String[]{"", "x", "0", ""};
        // четвёртый столбец — способ хранения; «float» означает IEEE-754 в четырёх байтах
        return new String[]{first.optString(0, ""), first.optString(1, "x"),
                first.optString(2, "0"), first.optString(3, "")};
    }

    private static String[] strings(JSONArray a) {
        if (a == null) return new String[0];
        String[] r = new String[a.length()];
        for (int i = 0; i < r.length; i++) r[i] = a.optString(i, "");
        return r;
    }

    public static Pack load(Context ctx, String romId) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 20);
        try (InputStream is = ctx.getAssets().open("romraider_ssm.json")) {
            byte[] b = new byte[32768];
            int n;
            while ((n = is.read(b)) > 0) bos.write(b, 0, n);
        }
        JSONObject root = new JSONObject(bos.toString("UTF-8"));
        Pack p = new Pack();
        p.romId = romId == null ? "" : romId;
        p.source = root.optString("source", "");

        JSONArray params = root.optJSONArray("params");
        for (int i = 0; params != null && i < params.length(); i++) {
            JSONObject o = params.getJSONObject(i);
            String[] c = firstConv(o);
            JSONArray a = o.optJSONArray("a");
            int addr = a != null ? a.optInt(0, -1) : -1;
            int len = a != null ? Math.max(1, a.optInt(1, 1)) : 1;
            p.params.add(new Def(o.optString("id"), title(o), o.optString("d", ""),
                    o.optInt("t", ECU), o.optInt("b", -1), o.optInt("cb", -1),
                    addr, len, c[0], c[1], c[2], "float".equals(c[3]), false,
                    strings(o.optJSONArray("dep"))));
        }

        JSONArray sw = root.optJSONArray("switches");
        for (int i = 0; sw != null && i < sw.length(); i++) {
            JSONObject o = sw.getJSONObject(i);
            p.switches.add(new Sw(o.optString("id"), title(o),
                    o.optInt("a", -1), o.optInt("bit", -1), o.optInt("b", -1)));
        }

        // Расширенные: берём только те, у которых есть адрес именно для этой прошивки.
        JSONArray ext = root.optJSONArray("ecuparams");
        for (int i = 0; ext != null && i < ext.length(); i++) {
            JSONObject o = ext.getJSONObject(i);
            JSONObject roms = o.optJSONObject("r");
            if (roms == null) continue;
            JSONArray a = roms.optJSONArray(p.romId);
            if (a == null) continue;
            String[] c = firstConv(o);
            p.extended.add(new Def(o.optString("id"), title(o), o.optString("d", ""),
                    ECU, -1, -1, a.optInt(0, -1), Math.max(1, a.optInt(1, 1)),
                    c[0], c[1], c[2], "float".equals(c[3]), true, new String[0]));
        }
        Collections.sort(p.extended, (x, y) -> x.name.compareToIgnoreCase(y.name));
        return p;
    }

    /**
     * Пересчёт сырого числа в человеческие единицы по формуле из определения — «x-40»,
     * «(x-128)*100/128», «x*100/255». Понимает только арифметику с одним неизвестным; формулы,
     * которые ссылаются на другие параметры (расход на сотню из скорости и расхода воздуха),
     * отсеиваются раньше по признаку {@link Def#derived()}.
     */
    public static double value(String expr, double raw) {
        try {
            return new Calc(expr, raw).all();
        } catch (Exception e) {
            return raw;
        }
    }

    /** Простейший разборщик арифметики: + − × ÷, скобки, число, x. Больше в формулах и не бывает. */
    private static final class Calc {
        private final String s;
        private final double x;
        private int i;

        Calc(String s, double x) {
            this.s = s;
            this.x = x;
        }

        double all() {
            double v = sum();
            if (i < s.length()) throw new IllegalArgumentException("лишнее в формуле: " + s);
            return v;
        }

        private void skip() {
            while (i < s.length() && s.charAt(i) == ' ') i++;
        }

        private double sum() {
            double v = product();
            while (true) {
                skip();
                if (i < s.length() && s.charAt(i) == '+') {
                    i++;
                    v += product();
                } else if (i < s.length() && s.charAt(i) == '-') {
                    i++;
                    v -= product();
                } else {
                    return v;
                }
            }
        }

        private double product() {
            double v = atom();
            while (true) {
                skip();
                if (i < s.length() && s.charAt(i) == '*') {
                    i++;
                    v *= atom();
                } else if (i < s.length() && s.charAt(i) == '/') {
                    i++;
                    v /= atom();
                } else {
                    return v;
                }
            }
        }

        private double atom() {
            skip();
            if (i >= s.length()) throw new IllegalArgumentException("формула обрывается");
            char c = s.charAt(i);
            if (c == '-') {
                i++;
                return -atom();
            }
            if (c == '+') {
                i++;
                return atom();
            }
            if (c == '(') {
                i++;
                double v = sum();
                skip();
                if (i < s.length() && s.charAt(i) == ')') i++;
                return v;
            }
            if (c == 'x' || c == 'X') {
                i++;
                return x;
            }
            int from = i;
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
            if (from == i) throw new IllegalArgumentException("не число: " + s.substring(i));
            return Double.parseDouble(s.substring(from, i));
        }
    }
}
