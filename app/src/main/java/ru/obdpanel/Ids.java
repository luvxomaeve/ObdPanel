package ru.obdpanel;

/** Идентификаторы показаний, общие для всех способов подключения. */
public final class Ids {
    private Ids() {
    }

    public static final int LOAD = 0x04;
    public static final int COOLANT = 0x05;
    public static final int FUEL_TRIM_SHORT = 0x06;
    public static final int FUEL_TRIM_LONG = 0x07;
    public static final int MAP = 0x0B;
    public static final int RPM = 0x0C;
    public static final int SPEED = 0x0D;
    public static final int TIMING = 0x0E;
    public static final int INTAKE = 0x0F;
    public static final int MAF = 0x10;
    public static final int THROTTLE = 0x11;
    public static final int FUEL_LEVEL = 0x2F;
    public static final int OIL_TEMP = 0x5C;

    public static final int VOLTAGE = 1000;
    public static final int FUEL_NOW = 1001;   // л/100 км (или л/ч на месте)
    public static final int FUEL_AVG = 1002;   // средний за поездку, л/100 км
    public static final int BOOST = 1003;      // наддув относительно атмосферы, бар
    public static final int ATF = 1004;        // температура масла АКПП
    public static final int GEAR = 1005;       // текущая передача АКПП
    public static final int KNOCK = 1006;      // коррекция угла по детонации, °
    public static final int AFR = 1007;        // состав смеси
    public static final int INJ_DUTY = 1008;   // загрузка форсунок, %
    public static final int PEAK_BOOST = 1009; // пик наддува + обороты в момент пика (составная плитка)
}
