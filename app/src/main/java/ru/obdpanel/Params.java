package ru.obdpanel;

/** Справочник всех показаний: название, единицы и шкала для стрелочного прибора. */
public final class Params {
    private Params() {
    }

    public static class P {
        public final int id;
        public final String name, unit, dial;
        public final int dec;
        /** Шкала прибора: границы, шаг подписей, делений в шаге, делитель подписей, знаков в подписях. */
        public final float min, max, major, div;
        public final int minor, labelDec;
        /** Начало красной зоны по умолчанию или NaN. */
        public final float zone;
        /** Ниже этого значения прибор считается «холодным» (для цветовых зон) или NaN, если неприменимо. */
        public final float cold;

        P(int id, String name, String unit, int dec, float min, float max, float major, int minor,
          float div, int labelDec, float zone, String dial) {
            this(id, name, unit, dec, min, max, major, minor, div, labelDec, zone, NO, dial);
        }

        P(int id, String name, String unit, int dec, float min, float max, float major, int minor,
          float div, int labelDec, float zone, float cold, String dial) {
            this.id = id;
            this.name = name;
            this.unit = unit;
            this.dec = dec;
            this.min = min;
            this.max = max;
            this.major = major;
            this.minor = minor;
            this.div = div;
            this.labelDec = labelDec;
            this.zone = zone;
            this.cold = cold;
            this.dial = dial != null ? dial : name.toUpperCase();
        }
    }

    private static final float NO = Float.NaN;

    /** Порядок здесь — порядок в списках выбора и порядок плиток «по умолчанию». */
    public static final P[] ALL = {
            new P(Ids.RPM, "Обороты", "об/мин", 0, 0, 8000, 1000, 4, 1000, 0, 6500, "ОБОРОТЫ ×1000"),
            new P(Ids.SPEED, "Скорость", "км/ч", 0, 0, 240, 40, 4, 1, 0, NO, null),
            new P(Ids.BOOST, "Наддув", "бар", 2, -1f, 1.5f, 0.5f, 5, 1, 1, 1.3f, null),
            new P(Ids.COOLANT, "Температура ОЖ", "°C", 0, 40, 130, 10, 2, 1, 0, 110, 60, null),
            new P(Ids.VOLTAGE, "Бортовая сеть", "В", 1, 8, 16, 2, 4, 1, 0, NO, null),
            new P(Ids.AFR, "Смесь (AFR)", "", 1, 8, 20, 2, 4, 1, 0, NO, null),
            new P(Ids.FUEL_NOW, "Расход сейчас", "л/100 км", 1, 0, 30, 5, 5, 1, 0, NO, null),
            new P(Ids.FUEL_AVG, "Средний расход", "л/100 км", 1, 0, 30, 5, 5, 1, 0, NO, null),
            new P(Ids.ATF, "Масло АКПП", "°C", 0, 20, 140, 20, 4, 1, 0, 120, 45, null),
            new P(Ids.GEAR, "Передача", "", 0, 0, 5, 1, 1, 1, 0, NO, null),
            new P(Ids.INTAKE, "Воздух на впуске", "°C", 0, -20, 100, 20, 4, 1, 0, NO, null),
            new P(Ids.KNOCK, "Детонация", "°", 1, -12, 4, 4, 4, 1, 0, NO, null),
            new P(Ids.THROTTLE, "Дроссель", "%", 0, 0, 100, 20, 4, 1, 0, NO, null),
            new P(Ids.INJ_DUTY, "Загрузка форсунок", "%", 0, 0, 100, 20, 4, 1, 0, 85, null),
            new P(Ids.TIMING, "Угол зажигания", "°", 1, -10, 50, 10, 5, 1, 0, NO, null),
            new P(Ids.FUEL_LEVEL, "Топливо в баке", "%", 0, 0, 100, 20, 4, 1, 0, NO, null),
            new P(Ids.OIL_TEMP, "Масло двигателя", "°C", 0, 40, 160, 20, 4, 1, 0, 130, 60, null),
            new P(Ids.LOAD, "Нагрузка двигателя", "%", 0, 0, 100, 20, 4, 1, 0, NO, null),
            new P(Ids.MAF, "Расход воздуха", "г/с", 1, 0, 300, 50, 5, 1, 0, NO, null),
            new P(Ids.MAP, "Давление во впуске", "кПа", 0, 0, 250, 50, 5, 1, 0, NO, null),
            new P(Ids.FUEL_TRIM_SHORT, "Коррекция кратк.", "%", 1, -30, 30, 10, 5, 1, 0, NO, null),
            new P(Ids.FUEL_TRIM_LONG, "Коррекция долг.", "%", 1, -30, 30, 10, 5, 1, 0, NO, null),
            new P(Ids.PEAK_BOOST, "Пик наддув", "бар", 2, -1f, 1.5f, 0.5f, 5, 1, 1, NO, null),
    };

    public static P get(int id) {
        for (P p : ALL) if (p.id == id) return p;
        return new P(id, "Параметр " + id, "", 1, 0, 100, 20, 4, 1, 0, NO, null);
    }
}
