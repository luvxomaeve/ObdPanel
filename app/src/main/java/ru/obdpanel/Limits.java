package ru.obdpanel;

import java.util.HashMap;
import java.util.Map;

/**
 * Критические значения показаний: для каждого параметра можно задать верхнюю и нижнюю границу
 * и нужен ли звуковой сигнал. Хранилище значений подставляется снаружи (настройки приложения).
 */
public class Limits {
    public interface Store {
        /** Сохранённая строка или null. */
        String get(String key);

        void put(String key, String value);

        void remove(String key);
    }

    /** Заводские пороги: {id, верхний, нижний, звук, пульсация}; NaN — порога нет. */
    private static final float[][] DEFAULTS = {
            {Ids.COOLANT, 105f, Float.NaN, 1, 1},
            {Ids.ATF, 120f, Float.NaN, 1, 1},
            {Ids.VOLTAGE, 15.2f, 11.8f, 1, 1},
            {Ids.OIL_TEMP, 130f, Float.NaN, 1, 1},
            {Ids.RPM, 6500f, Float.NaN, 0, 1},
            {Ids.KNOCK, Float.NaN, -4f, 0, 1},
    };

    private final Store store;
    private final Map<Integer, Boolean> active = new HashMap<>();

    public Limits(Store store) {
        this.store = store;
    }

    private static float def(int id, int column) {
        for (float[] d : DEFAULTS) if ((int) d[0] == id) return d[column];
        // у параметра нет заводского порога: звук и пульсация всё равно считаются включёнными,
        // чтобы заданный вручную порог сразу было и слышно, и видно
        return column >= 3 ? 1 : Float.NaN;
    }

    private float read(String key, float fallback) {
        String s = store.get(key);
        if (s == null) return fallback;
        if (s.isEmpty()) return Float.NaN; // порог выключен пользователем
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Верхний порог или NaN. */
    public float hi(int id) {
        return read("hi_" + id, def(id, 1));
    }

    /** Нижний порог или NaN. */
    public float lo(int id) {
        return read("lo_" + id, def(id, 2));
    }

    public boolean sound(int id) {
        String s = store.get("snd_" + id);
        return s == null ? def(id, 3) != 0 : s.equals("1");
    }

    /** Подсвечивать прибор пульсацией, пока показание за порогом. */
    public boolean pulse(int id) {
        String s = store.get("pls_" + id);
        return s == null ? def(id, 4) != 0 : s.equals("1");
    }

    /**
     * Громкость сигнала этого параметра, 1–100. Своя у каждого параметра: на одном предупреждение
     * нужно громкое (наддув), на другом достаточно тихого (напряжение).
     */
    public int volume(int id) {
        String s = store.get("vol_" + id);
        if (s == null) return 100;
        try {
            return Math.max(1, Math.min(100, Integer.parseInt(s)));
        } catch (NumberFormatException e) {
            return 100;
        }
    }

    public void set(int id, float hi, float lo, boolean sound, boolean pulse, int volume) {
        store.put("hi_" + id, Float.isNaN(hi) ? "" : String.valueOf(hi));
        store.put("lo_" + id, Float.isNaN(lo) ? "" : String.valueOf(lo));
        store.put("snd_" + id, sound ? "1" : "0");
        store.put("pls_" + id, pulse ? "1" : "0");
        store.put("vol_" + id, String.valueOf(Math.max(1, Math.min(100, volume))));
        active.remove(id);
    }

    public void reset(int id) {
        store.remove("hi_" + id);
        store.remove("lo_" + id);
        store.remove("snd_" + id);
        store.remove("pls_" + id);
        store.remove("vol_" + id);
        active.remove(id);
    }

    /** Нарушает ли значение порог. */
    public boolean breached(int id, double v) {
        float h = hi(id), l = lo(id);
        return (!Float.isNaN(h) && v >= h) || (!Float.isNaN(l) && v <= l);
    }

    /**
     * Запас на возврат: 2% от всей шкалы параметра. Нужен от дребезга у самого порога.
     * Температура ОЖ может часами держаться около 97 при пороге 97 — без запаса каждое
     * колебание на десятую градуса считалось бы новым срабатыванием, со звуком и полосой.
     * Для температуры запас выходит около полутора градусов, для наддува — около шести сотых бара.
     */
    private double release(int id) {
        Params.P q = Params.get(id);
        return Math.abs(q.max - q.min) * 0.02;
    }

    /**
     * Та же проверка, но со сдвинутым порогом возврата: пока тревога активна, снять её можно
     * только уйдя за порог с запасом. Иначе — срабатывание по обычному порогу.
     */
    private boolean breachedWithHysteresis(int id, double v, boolean wasActive) {
        if (!wasActive) return breached(id, v);
        float h = hi(id), l = lo(id);
        double m = release(id);
        return (!Float.isNaN(h) && v >= h - m) || (!Float.isNaN(l) && v <= l + m);
    }

    /**
     * Учитывает новое значение. Возвращает +1, если тревога только что началась,
     * -1 — только что закончилась, 0 — без изменений.
     */
    public int update(int id, double v) {
        Boolean was = active.get(id);
        boolean now = breachedWithHysteresis(id, v, was != null && was);
        if (now && (was == null || !was)) {
            active.put(id, true);
            return 1;
        }
        if (!now && was != null && was) {
            active.put(id, false);
            return -1;
        }
        return 0;
    }

    public boolean isActive(int id) {
        Boolean a = active.get(id);
        return a != null && a;
    }

    public boolean anyActive() {
        for (Boolean a : active.values()) if (a) return true;
        return false;
    }

    public void clearActive() {
        active.clear();
    }
}
