package ru.obdpanel;

import java.util.ArrayList;
import java.util.List;

/**
 * Результат проверки машины: по каждой записи справочника — отдаёт её этот автомобиль или нет, и
 * что именно приходит.
 * <p>
 * Четыре состояния вместо двух, и это принципиально. «Нет данных» на стоянке не значит, что
 * параметра нет: скорость, фазы, давление наддува оживают только в движении или под нагрузкой.
 * Поэтому отдельно различаются «машина говорит, что такого параметра у неё нет» (бит возможностей
 * в нуле — выбирать нечего) и «параметр есть, но сейчас стоит» (выбирать можно, смотреть надо на
 * ходу). И отдельно — «бит стоит, а ответа нет»: это брак в определении или в опросе, и такое надо
 * видеть, а не прятать.
 */
public final class SsmScan {
    /** Значение приходит и меняется между замерами. */
    public static final int DATA = 0;
    /** Параметр поддержан, ответ есть, но значение не меняется (часто ноль) — ждёт движения. */
    public static final int IDLE = 1;
    /** Бит возможностей стоит, но блок не ответил или отдал одни единицы. */
    public static final int SILENT = 2;
    /** Машина сообщила, что такого параметра у неё нет. */
    public static final int ABSENT = 3;

    public static final class Row {
        public final String id, name, unit, about;
        public final int status;
        /** Пересчитанное значение; NaN, если его нет. */
        public final double value;
        /** Для переключателя: включён ли он. */
        public final boolean on;
        public final boolean isSwitch, extended;
        public final int dec;

        Row(String id, String name, String unit, String about, int status, double value,
            boolean on, boolean isSwitch, boolean extended, int dec) {
            this.id = id;
            this.name = name;
            this.unit = unit;
            this.about = about;
            this.status = status;
            this.value = value;
            this.on = on;
            this.isSwitch = isSwitch;
            this.extended = extended;
            this.dec = dec;
        }

        /** Можно ли взять этот параметр в рабочий набор. */
        public boolean usable() {
            return status == DATA || status == IDLE;
        }

        public String statusText() {
            switch (status) {
                case DATA:
                    return "идут данные";
                case IDLE:
                    return "есть, сейчас стоит";
                case SILENT:
                    return "не отвечает";
                default:
                    return "нет у этой машины";
            }
        }
    }

    public final List<Row> params = new ArrayList<>();
    public final List<Row> switches = new ArrayList<>();
    public final List<Row> extended = new ArrayList<>();
    public String romId = "", source = "";
    /** Сколько адресов пришлось прочитать, чтобы собрать картину — видно цену проверки. */
    public int reads;
    public long tookMs;

    public int count(List<Row> rows, int status) {
        int n = 0;
        for (Row r : rows) if (r.status == status) n++;
        return n;
    }

    /** Короткая сводка для заголовка экрана и для журнала. */
    public String summary() {
        return "параметров " + (params.size() - count(params, ABSENT)) + " из " + params.size()
                + ", переключателей " + (switches.size() - count(switches, ABSENT)) + " из " + switches.size()
                + ", расширенных " + extended.size()
                + ", прочитано адресов " + reads + " за " + (tookMs / 1000) + " с";
    }
}
