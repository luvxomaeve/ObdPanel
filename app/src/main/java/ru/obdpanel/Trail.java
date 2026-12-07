package ru.obdpanel;

/**
 * Настройки "шлейфа прогрева": полупрозрачная подсветка у шкалы, которая меняет цвет
 * по мере прогрева параметра (холодно → прогрев → готово). Включается по каждому прибору
 * отдельно; форма, цвета и интенсивность — общие для всех приборов.
 */
public class Trail {
    public interface Store {
        String get(String key);

        void put(String key, String value);

        void remove(String key);
    }

    /** Ровный наружный край, рваный/воздушный внутренний. */
    public static final int SHAPE_RAGGED = 0;
    /** Воздушное облако из полупрозрачных пятен. */
    public static final int SHAPE_CLOUD = 1;
    /** Ровный наружный край, ступенчатый внутренний. */
    public static final int SHAPE_STEPPED = 2;

    public static final int DEF_COLD = 0xFF3B82F6;
    public static final int DEF_MID = 0xFF2ECC71;
    public static final int DEF_READY = 0xFFFF8A00;

    private final Store store;

    public Trail(Store store) {
        this.store = store;
    }

    public boolean enabled(int id) {
        return "1".equals(store.get("warm_on_" + id));
    }

    public void setEnabled(int id, boolean on) {
        store.put("warm_on_" + id, on ? "1" : "0");
    }

    /** Порог «холодно → прогрев» для параметра (из настроек либо по умолчанию). */
    public float cold(Params.P q) {
        Float s = readFloat("warm_cold_" + q.id);
        if (s != null) return s;
        if (!Float.isNaN(q.cold)) return q.cold;
        return q.min + (q.max - q.min) * 0.3f;
    }

    /** Порог «прогрев → готово» для параметра (из настроек либо по умолчанию). */
    public float ready(Params.P q) {
        Float s = readFloat("warm_ready_" + q.id);
        if (s != null) return s;
        if (!Float.isNaN(q.cold)) return q.cold + (q.max - q.min) * 0.15f;
        return q.min + (q.max - q.min) * 0.6f;
    }

    public void setThresholds(int id, float cold, float ready) {
        store.put("warm_cold_" + id, String.valueOf(cold));
        store.put("warm_ready_" + id, String.valueOf(ready));
    }

    public int style() {
        Integer s = readInt("warm_style");
        return s == null ? SHAPE_RAGGED : s;
    }

    public void setStyle(int style) {
        store.put("warm_style", String.valueOf(style));
    }

    public int coldColor() {
        Integer c = readInt("warm_c_cold");
        return c == null ? DEF_COLD : c;
    }

    public int midColor() {
        Integer c = readInt("warm_c_mid");
        return c == null ? DEF_MID : c;
    }

    public int readyColor() {
        Integer c = readInt("warm_c_ready");
        return c == null ? DEF_READY : c;
    }

    public void setColors(int cold, int mid, int ready) {
        store.put("warm_c_cold", String.valueOf(cold));
        store.put("warm_c_mid", String.valueOf(mid));
        store.put("warm_c_ready", String.valueOf(ready));
    }

    /** Интенсивность подсветки шлейфа: 0.2 (слабая) .. 1.0 (насыщенная). */
    public float intensity() {
        Float v = readFloat("warm_intensity");
        return v == null ? 1f : v;
    }

    public void setIntensity(float v) {
        store.put("warm_intensity", String.valueOf(v));
    }

    private Float readFloat(String key) {
        String s = store.get(key);
        if (s == null) return null;
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Integer readInt(String key) {
        String s = store.get(key);
        if (s == null) return null;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
