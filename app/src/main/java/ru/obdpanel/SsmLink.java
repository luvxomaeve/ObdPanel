package ru.obdpanel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Subaru по родному протоколу SSM через Tactrix OpenPort 2.0 (K-линия, машины примерно 2001–2008 годов).
 * Таблицы адресов и битов возможностей — из проекта Subaru SSM Dashboard (GPL-3.0), RomRaider и FreeSSM.
 */
public class SsmLink implements CarLink {
    public interface PortOpener {
        OpenPort2.Port open() throws Exception;
    }

    public static class DtcDef {
        public String code, text;
        public int tmp, mem, bit;
    }

    public interface DtcSource {
        List<DtcDef> load(boolean twoDigit) throws Exception;
    }

    // адреса ЭБУ двигателя
    static final int COOLANT = 0x08, AF_CORR = 0x09, AF_LEARN = 0x0A, MAP = 0x0D, RPM_H = 0x0E, RPM_L = 0x0F,
            SPEED = 0x10, TIMING = 0x11, INTAKE = 0x12, MAF_H = 0x13, MAF_L = 0x14, THROTTLE = 0x15,
            BATTERY = 0x1C, INJ_PW = 0x20, KNOCK = 0x22, ATM = 0x23, BOOST = 0x24, AF_SENSOR = 0x46;
    // адреса блока АКПП
    static final int ATF_OLD = 0x49, GEAR = 0x4A, ATF_NEW = 0x56;

    /** {адрес, номер байта возможностей, бит}. */
    private static final int[][] CAPS = {
            {COOLANT, 0, 6}, {RPM_H, 0, 0}, {RPM_L, 0, 0}, {SPEED, 1, 7}, {TIMING, 1, 6}, {INTAKE, 1, 5},
            {MAF_H, 1, 4}, {MAF_L, 1, 4}, {THROTTLE, 1, 3}, {BATTERY, 2, 7}, {INJ_PW, 2, 3}, {KNOCK, 2, 1},
            {ATM, 2, 0}, {BOOST, 3, 7}, {AF_CORR, 0, 5}, {AF_LEARN, 0, 4}, {AF_SENSOR, 7, 5}, {MAP, 0, 1},
    };
    private static final int[] FAST_ALL = {RPM_H, RPM_L, SPEED, MAF_H, MAF_L, THROTTLE, MAP, ATM, BOOST,
            TIMING, KNOCK, INJ_PW};
    /**
     * Масштаб давления по стандарту SSM: параметр «Manifold Absolute Pressure» (адрес 0x0D)
     * пересчитывается как value*37/255 psi, то есть 37 psi на весь байт. В кПа это ровно
     * 1,0004 кПа на единицу — сырой байт и есть давление в кПа. Те же единицы у атмосферного
     * давления (0x23) и у относительного давления (0x24, со смещением 128).
     */
    private static final double KPA_PER_COUNT = 37.0 * 6.894757 / 255.0;
    /** Атмосферное давление, если ЭБУ его не отдаёт: средний уровень моря. */
    private static final double BARO_DEFAULT_KPA = 101.3;
    /**
     * Границы правдоподобия для атмосферного давления. Ниже — высокогорье, выше физически не
     * бывает. Проверка нужна потому, что на этой прошивке регистр 0x23 отдаёт постоянные 150
     * (≈150 кПа), чего не существует: значит, атмосферного давления там нет и верить ему нельзя.
     */
    private static final double BARO_MIN_KPA = 80, BARO_MAX_KPA = 110;
    /** Глубже вакуума в 1 бар не бывает физически — только страховка от выбросов. */
    private static final double BOOST_VACUUM_FLOOR = -1.0;
    /** Атмосферное давление, запомненное при неработающем двигателе (MAP = атмосфера). */
    private double learnedBaroKpa = Double.NaN;

    /**
     * Замер атмосферы берём только на полностью остановленном двигателе и только когда показание
     * успокоилось. На выбеге обороты проходят через сотни, а во впуске ещё держится разрежение —
     * в журнале это выглядело как пять замеров подряд за три секунды, от 83 до 96 кПа. Запомнить
     * 83 вместо 96 — это сдвиг всего наддува на 0,13 бар.
     */
    private static final int BARO_SAMPLES = 8;
    private static final long BARO_WINDOW_MS = 2000;
    private static final double BARO_SPREAD_KPA = 1.5;
    private final double[] baroRing = new double[BARO_SAMPLES];
    private final long[] baroRingAt = new long[BARO_SAMPLES];
    private int baroRingLen;
    /**
     * Наддув пишется ещё и в журнал действий — тот, в отличие от журнала обмена, лежит в файле и сам
     * копируется на флешку, поэтому заезд не теряется, даже если заглушить машину и закрыть
     * приложение. Чтобы журнал не залило, на холостых и в спокойной езде пишем раз в 5 секунд, а под
     * нагрузкой (там и интересен наддув) — несколько раз в секунду, плюс каждый новый максимум.
     */
    private long lastBoostLogMs;
    private double maxLoggedBoost = Double.NaN;
    /** Временное: пишем сырые байты MAP/ATM/BOOST и посчитанное давление в журнал на каждый опрос —
     * чтобы подобрать правильную формулу калибровки датчика наддува. Потом убрать (см. задачу). */
    private static final boolean LOG_BOOST_RAW = true;
    private static final int[] SLOW_ALL = {COOLANT, INTAKE, BATTERY, AF_CORR, AF_LEARN, AF_SENSOR};

    private final PortOpener opener;
    private final DtcSource dtcSource;
    private final TraceLog log;
    private OpenPort2 op;
    private Ssm ssm;
    private byte[] caps = new byte[0];
    private byte[] tcuCaps;
    private int[] fast = new int[0], slow = new int[0], tcu = new int[0];
    private int tcuMisses;
    private String romId = "";

    /**
     * Хранилище атмосферного давления между запусками. Атмосферу можно измерить только при
     * неработающем двигателе (тогда во впуске стоит ровно атмосфера), а приложение чаще запускают
     * на заведённой машине — поэтому запомненное значение надо сохранять, иначе каждый раз берётся
     * 101,3 кПа и весь наддув уезжает на разницу с реальной погодой.
     */
    public interface Baro {
        /** Сохранённое давление в кПа или NaN, если ещё не измеряли. */
        double get();

        void put(double kpa);
    }

    private final Baro baroStore;

    public SsmLink(PortOpener opener, DtcSource dtcSource, TraceLog log) {
        this(opener, dtcSource, log, null);
    }

    public SsmLink(PortOpener opener, DtcSource dtcSource, TraceLog log, Baro baroStore) {
        this.opener = opener;
        this.dtcSource = dtcSource;
        this.log = log;
        this.baroStore = baroStore;
        if (baroStore != null) {
            double saved = baroStore.get();
            if (saved >= BARO_MIN_KPA && saved <= BARO_MAX_KPA) learnedBaroKpa = saved;
        }
    }

    @Override
    public String name() {
        return "OpenPort 2.0, Subaru" + (romId.isEmpty() ? "" : " (ROM " + romId + ")");
    }

    private static boolean bit(byte[] c, int index, int bit) {
        return index >= 0 && index < c.length && ((c[index] >> bit) & 1) == 1;
    }

    /** Нумерация FreeSSM: байт возможностей считается с 8-го. */
    private boolean flag(int byteIndex, int b) {
        return bit(caps, byteIndex - 8, b);
    }

    /** false только когда блок прямо сообщил, что параметра нет (тогда по адресу лежит мусор). */
    private boolean reported(int addr) {
        for (int[] c : CAPS) {
            if (c[0] == addr) return c[1] >= caps.length || bit(caps, c[1], c[2]);
        }
        return true;
    }

    private int[] filter(int[] all) {
        List<Integer> out = new ArrayList<>();
        for (int a : all) if (reported(a)) out.add(a);
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    private static boolean in(int[] arr, int a) {
        for (int x : arr) if (x == a) return true;
        return false;
    }

    @Override
    public void connect() throws Exception {
        OpenPort2.Port port = opener.open();
        op = new OpenPort2(port, log);
        op.open();
        log.add("OpenPort: прошивка " + op.firmware);
        if (op.vbatt >= 0 && op.vbatt < 6000) {
            throw new IOException("на разъёме OBD нет питания — проверьте, что адаптер вставлен в машину");
        }
        ssm = new Ssm(packet -> op.sendKLine(packet), log);
        op.setListener((protocol, status, data) -> {
            if (protocol == OpenPort2.ISO9141 && data.length > 0) ssm.feed(data);
        });
        op.openKLine();

        byte[] init = null;
        for (int i = 0; i < 3 && init == null; i++) init = ssm.init(Ssm.ECU);
        if (init == null) throw new IOException("ЭБУ не отвечает — включите зажигание");
        romId = TraceLog.hex(java.util.Arrays.copyOfRange(init, 4, 9)).replace(" ", "");
        caps = java.util.Arrays.copyOfRange(init, 9, init.length);
        log.add("ЭБУ: ROM " + romId + ", возможности " + TraceLog.hex(caps));
        fast = filter(FAST_ALL);
        slow = filter(SLOW_ALL);

        // блок АКПП есть не на всех машинах (на «механике» его нет) — молчание не ошибка
        byte[] t = ssm.init(Ssm.TCU);
        if (t != null) {
            tcuCaps = java.util.Arrays.copyOfRange(t, 9, t.length);
            List<Integer> a = new ArrayList<>();
            if (bit(tcuCaps, 17 - 8, 1)) a.add(ATF_NEW);
            else if (bit(tcuCaps, 16 - 8, 6)) a.add(ATF_OLD);
            if (bit(tcuCaps, 16 - 8, 5)) a.add(GEAR);
            tcu = new int[a.size()];
            for (int i = 0; i < tcu.length; i++) tcu[i] = a.get(i);
            log.add("АКПП: возможности " + TraceLog.hex(tcuCaps));
        }
    }

    @Override
    public boolean has(int id) {
        switch (id) {
            case Ids.RPM:
                return in(fast, RPM_H);
            case Ids.SPEED:
                return in(fast, SPEED);
            case Ids.MAF:
            case Ids.FUEL_NOW:
            case Ids.FUEL_AVG:
                return in(fast, MAF_H);
            case Ids.THROTTLE:
                return in(fast, THROTTLE);
            case Ids.MAP:
                return in(fast, MAP);
            case Ids.BOOST:
            case Ids.PEAK_BOOST:
                return (in(fast, MAP) && in(fast, ATM)) || in(fast, BOOST);
            case Ids.TIMING:
                return in(fast, TIMING);
            case Ids.KNOCK:
                return in(fast, KNOCK);
            case Ids.INJ_DUTY:
                return in(fast, INJ_PW) && in(fast, RPM_H);
            case Ids.COOLANT:
                return in(slow, COOLANT);
            case Ids.INTAKE:
                return in(slow, INTAKE);
            case Ids.VOLTAGE:
                return in(slow, BATTERY);
            case Ids.FUEL_TRIM_SHORT:
                return in(slow, AF_CORR);
            case Ids.FUEL_TRIM_LONG:
                return in(slow, AF_LEARN);
            case Ids.AFR:
                return in(slow, AF_SENSOR);
            case Ids.ATF:
                return in(tcu, ATF_NEW) || in(tcu, ATF_OLD);
            case Ids.GEAR:
                return in(tcu, GEAR);
            default:
                return false;
        }
    }

    private static Map<Integer, Integer> map(int[] addrs, byte[] raw) {
        Map<Integer, Integer> m = new HashMap<>();
        for (int i = 0; i < addrs.length && i < raw.length; i++) m.put(addrs[i], raw[i] & 0xFF);
        return m;
    }

    private static void gap() throws IOException {
        try {
            Thread.sleep(12);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException();
        }
    }

    @Override
    public boolean poll(boolean slowToo, Sink sink) throws IOException {
        if (fast.length == 0) return false;
        byte[] raw = ssm.read(fast, Ssm.ECU);
        if (raw == null) return false;
        Map<Integer, Integer> v = map(fast, raw);
        Integer rh = v.get(RPM_H), rl = v.get(RPM_L);
        double rpm = -1;
        if (rh != null && rl != null) {
            rpm = ((rh << 8) | rl) / 4.0;
            sink.value(Ids.RPM, rpm);
        }
        if (v.containsKey(SPEED)) sink.value(Ids.SPEED, v.get(SPEED));
        Integer mh = v.get(MAF_H), ml = v.get(MAF_L);
        if (mh != null && ml != null) {
            double maf = ((mh << 8) | ml) / 100.0;
            // 0xFFFF и подобное — мусор по адресу, которого у этой прошивки нет
            if (maf <= 640) sink.value(Ids.MAF, maf);
        }
        if (v.containsKey(THROTTLE)) sink.value(Ids.THROTTLE, v.get(THROTTLE) * 100.0 / 255.0);
        if (v.containsKey(TIMING)) sink.value(Ids.TIMING, (v.get(TIMING) - 128) / 2.0);
        if (v.containsKey(KNOCK) && v.get(KNOCK) != 0xFF) sink.value(Ids.KNOCK, (v.get(KNOCK) - 128) / 2.0);
        if (v.containsKey(INJ_PW) && rpm >= 0) sink.value(Ids.INJ_DUTY, v.get(INJ_PW) * 0.256 * rpm / 1200.0);
        // Давление во впуске — прямо в кПа по стандартному масштабу SSM, без поправок.
        Double mapKpa = null;
        if (v.containsKey(MAP)) {
            mapKpa = v.get(MAP) * KPA_PER_COUNT;
            sink.value(Ids.MAP, mapKpa);
        }
        // Наддув — это разница между давлением во впуске и атмосферным, в барах.
        //
        // Раньше здесь стояли два подгоночных множителя (×2 на наддуве и ×0,4 на разрежении). Они
        // компенсировали не масштаб датчика, а негодное атмосферное давление: регистр 0x23 на этой
        // прошивке отдаёт постоянные 150 единиц (≈150 кПа), а столько атмосферного давления не бывает
        // нигде на земле. Из-за этого разница MAP−ATM всегда уезжала примерно на −55 кПа, на
        // разрежении упиралась в ограничение, а на наддуве случайно «сходилась» с бустметром именно
        // в районе 1 бар — потому множитель ×2 и казался подтверждённым. На 0,5 бар та же формула
        // давала около нуля.
        //
        // Правильный путь: взять атмосферное давление из регистра только если оно правдоподобно,
        // иначе запомнить его по самому MAP при неработающем двигателе (тогда во впуске стоит ровно
        // атмосфера) и в крайнем случае взять 101,3 кПа.
        if (mapKpa == null || rpm != 0 || mapKpa < BARO_MIN_KPA || mapKpa > BARO_MAX_KPA) {
            baroRingLen = 0;   // двигатель крутится или показание вне разумного — копим заново
        } else {
            long now = System.currentTimeMillis();
            if (baroRingLen == BARO_SAMPLES) {
                System.arraycopy(baroRing, 1, baroRing, 0, BARO_SAMPLES - 1);
                System.arraycopy(baroRingAt, 1, baroRingAt, 0, BARO_SAMPLES - 1);
                baroRingLen--;
            }
            baroRing[baroRingLen] = mapKpa;
            baroRingAt[baroRingLen] = now;
            baroRingLen++;
            if (baroRingLen == BARO_SAMPLES && now - baroRingAt[0] >= BARO_WINDOW_MS) {
                double lo = baroRing[0], hi = baroRing[0], sum = 0;
                for (int i = 0; i < BARO_SAMPLES; i++) {
                    lo = Math.min(lo, baroRing[i]);
                    hi = Math.max(hi, baroRing[i]);
                    sum += baroRing[i];
                }
                // показание успокоилось — только теперь это действительно атмосфера
                if (hi - lo <= BARO_SPREAD_KPA) {
                    double baro = sum / BARO_SAMPLES;
                    boolean changed = Double.isNaN(learnedBaroKpa)
                            || Math.abs(learnedBaroKpa - baro) >= 1.0;
                    learnedBaroKpa = baro;
                    // сохраняем, чтобы следующий запуск на заведённой машине не скатился к 101,3 кПа
                    if (changed && baroStore != null) {
                        baroStore.put(baro);
                        ActLog.add(String.format(java.util.Locale.US,
                                "АТМОСФЕРА измерена при неработающем двигателе: %.0f кПа (запомнена)", baro));
                    }
                    baroRingLen = 0;
                }
            }
        }
        double atmKpa = Double.NaN;
        String baroFrom = "регистр";
        if (v.containsKey(ATM)) {
            double a = v.get(ATM) * KPA_PER_COUNT;
            if (a >= BARO_MIN_KPA && a <= BARO_MAX_KPA) atmKpa = a;
        }
        if (Double.isNaN(atmKpa)) {
            if (!Double.isNaN(learnedBaroKpa)) {
                atmKpa = learnedBaroKpa;
                baroFrom = "запомнено";
            } else {
                atmKpa = BARO_DEFAULT_KPA;
                baroFrom = "по умолчанию";
            }
        }
        if (mapKpa != null) {
            double boost = Math.max((mapKpa - atmKpa) / 100.0, BOOST_VACUUM_FLOOR);
            sink.value(Ids.BOOST, boost);
            logBoostToActions(rpm, v.get(THROTTLE), v.get(SPEED), v.get(MAP), mapKpa,
                    atmKpa, baroFrom, v.get(BOOST), boost);
            if (LOG_BOOST_RAW) {
                Integer thr = v.get(THROTTLE);
                Integer spd = v.get(SPEED);
                // в журнал пишем и то, что дал бы собственный регистр относительного давления ЭБУ
                // (0x24) — по реальному заезду сравним, какой источник точнее
                Integer rel = v.get(BOOST);
                log.add(String.format(java.util.Locale.US,
                        "НАДДУВ: об=%.0f скор=%s дросс=%s%% map=%d(%.0fкПа) атм=%.0fкПа(%s) "
                                + "рег24=%s итог=%.3f бар",
                        rpm, spd == null ? "?" : String.valueOf(spd),
                        thr == null ? "?" : String.valueOf(Math.round(thr * 100.0 / 255.0)),
                        v.get(MAP), mapKpa, atmKpa, baroFrom,
                        rel == null ? "нет" : String.format(java.util.Locale.US, "%d(%.2f бар)",
                                rel, (rel - 128) * KPA_PER_COUNT / 100.0),
                        boost));
            }
        } else if (v.containsKey(BOOST)) {
            // MAP недоступен — берём собственный регистр относительного давления ЭБУ
            double boost = Math.max((v.get(BOOST) - 128) * KPA_PER_COUNT / 100.0, BOOST_VACUUM_FLOOR);
            sink.value(Ids.BOOST, boost);
            logBoostToActions(rpm, v.get(THROTTLE), v.get(SPEED), null, Double.NaN,
                    Double.NaN, "MAP недоступен", v.get(BOOST), boost);
            if (LOG_BOOST_RAW) {
                log.add(String.format(java.util.Locale.US,
                        "НАДДУВ: об=%.0f рег24=%d итог=%.3f бар", rpm, v.get(BOOST), boost));
            }
        }

        if (slowToo) {
            if (slow.length > 0) {
                gap();
                byte[] s = ssm.read(slow, Ssm.ECU);
                if (s != null) {
                    Map<Integer, Integer> m = map(slow, s);
                    if (m.containsKey(COOLANT)) sink.value(Ids.COOLANT, m.get(COOLANT) - 40);
                    if (m.containsKey(INTAKE)) sink.value(Ids.INTAKE, m.get(INTAKE) - 40);
                    if (m.containsKey(BATTERY)) sink.value(Ids.VOLTAGE, m.get(BATTERY) * 0.08);
                    if (m.containsKey(AF_CORR)) sink.value(Ids.FUEL_TRIM_SHORT, (m.get(AF_CORR) - 128) * 100.0 / 128.0);
                    if (m.containsKey(AF_LEARN)) sink.value(Ids.FUEL_TRIM_LONG, (m.get(AF_LEARN) - 128) * 100.0 / 128.0);
                    if (m.containsKey(AF_SENSOR) && m.get(AF_SENSOR) != 0) sink.value(Ids.AFR, m.get(AF_SENSOR) / 128.0 * 14.7);
                }
            }
            if (tcu.length > 0 && tcuMisses < 5) {
                gap();
                byte[] t = ssm.read(tcu, Ssm.TCU);
                if (t == null) {
                    tcuMisses++;
                } else {
                    tcuMisses = 0;
                    Map<Integer, Integer> m = map(tcu, t);
                    if (m.containsKey(ATF_NEW)) sink.value(Ids.ATF, m.get(ATF_NEW) - 50);
                    else if (m.containsKey(ATF_OLD)) sink.value(Ids.ATF, ATF_TABLE[m.get(ATF_OLD)]);
                    if (m.containsKey(GEAR)) sink.value(Ids.GEAR, m.get(GEAR) + 1);
                }
            }
        }
        gap();
        return true;
    }

    /** Какие биты возможностей включают блок кодов OBD-II с этим адресом (как в FreeSSM). */
    /**
     * Строка о наддуве в журнал действий (файл на флешке). Под нагрузкой — часто, в спокойной
     * езде — раз в 5 секунд, и обязательно на каждом новом максимуме, чтобы пик заезда не пропал.
     */
    private void logBoostToActions(double rpm, Integer thrRaw, Integer spd, Integer mapRaw,
                                   double mapKpa, double atmKpa, String baroFrom,
                                   Integer relRaw, double boost) {
        try {
            int thr = thrRaw == null ? -1 : (int) Math.round(thrRaw * 100.0 / 255.0);
            boolean underLoad = boost > 0.05 || thr > 40;
            boolean newPeak = boost > 0.2 && (Double.isNaN(maxLoggedBoost) || boost > maxLoggedBoost + 0.05);
            long now = System.currentTimeMillis();
            if (!newPeak && now - lastBoostLogMs < (underLoad ? 300 : 5000)) return;
            lastBoostLogMs = now;
            if (newPeak) maxLoggedBoost = boost;
            ActLog.add(String.format(java.util.Locale.US,
                    "НАДДУВ %+.2f бар%s | об=%.0f скор=%s дросс=%s%% | map=%d → %.0f кПа, "
                            + "атм=%.0f кПа (%s), рег24=%s",
                    boost, newPeak ? " ← новый максимум" : "", rpm,
                    spd == null ? "?" : String.valueOf(spd),
                    thr < 0 ? "?" : String.valueOf(thr),
                    mapRaw == null ? -1 : mapRaw, mapKpa, atmKpa, baroFrom,
                    relRaw == null ? "нет" : String.format(java.util.Locale.US, "%d → %+.2f бар",
                            relRaw, (relRaw - 128) * KPA_PER_COUNT / 100.0)));
        } catch (Throwable ignored) {
            // журнал не должен мешать опросу машины
        }
    }

    private boolean blockEnabled(int tmp) {
        if (tmp >= 0x8E && tmp <= 0xAD) return flag(37, 4) || flag(37, 6);
        if (tmp >= 0xF0 && tmp <= 0xF3) return flag(36, 0);
        if (tmp >= 0x123 && tmp <= 0x12A) return flag(47, 7);
        if (tmp >= 0x150 && tmp <= 0x154) return flag(47, 6);
        if (tmp >= 0x160 && tmp <= 0x164) return flag(47, 5);
        if (tmp >= 0x174 && tmp <= 0x17A) return flag(47, 4);
        if ((tmp >= 0x1C1 && tmp <= 0x1C6) || (tmp >= 0x20A && tmp <= 0x20D)) return flag(58, 6);
        return flag(58, 5);
    }

    // ---- коды неисправностей ----
    private List<DtcDef> dtcDefs;
    private List<int[]> dtcChunks;
    /** Состояние фонового обхода: номер следующей порции и прочитанное. */
    private int scanAt;
    private final Map<Integer, Integer> scanValues = new HashMap<>();
    private long scanDoneAt;
    private static final long SCAN_PAUSE_MS = 30000;
    private static final int CHUNK = 12;

    /** Таблица кодов этого блока и адреса, разбитые на порции (один раз за подключение). */
    private void prepareDtc() throws IOException {
        if (dtcDefs != null) return;
        List<DtcDef> defs;
        try {
            boolean twoDigit = flag(37, 7);
            List<DtcDef> all = dtcSource.load(twoDigit);
            if (twoDigit) {
                defs = all;
            } else {
                defs = new ArrayList<>();
                for (DtcDef d : all) if (blockEnabled(d.tmp)) defs.add(d);
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("не удалось загрузить таблицу кодов");
        }
        TreeSet<Integer> addrs = new TreeSet<>();
        for (DtcDef d : defs) {
            addrs.add(d.tmp);
            addrs.add(d.mem);
        }
        List<Integer> list = new ArrayList<>(addrs);
        List<int[]> chunks = new ArrayList<>();
        for (int from = 0; from < list.size(); from += CHUNK) {
            int n = Math.min(CHUNK, list.size() - from);
            int[] chunk = new int[n];
            for (int i = 0; i < n; i++) chunk[i] = list.get(from + i);
            chunks.add(chunk);
        }
        dtcChunks = chunks;
        dtcDefs = defs;
    }

    private List<String> decodeDtc(Map<Integer, Integer> values) {
        List<String> out = new ArrayList<>();
        for (DtcDef d : dtcDefs) {
            // 0xFF — адреса у этого блока нет, там мусор
            Integer t = values.get(d.tmp), m = values.get(d.mem);
            boolean cur = t != null && t != 0xFF && ((t >> d.bit) & 1) == 1;
            boolean mem = m != null && m != 0xFF && ((m >> d.bit) & 1) == 1;
            if (!cur && !mem) continue;
            String when = cur && mem ? "сейчас и в памяти" : cur ? "сейчас" : "в памяти";
            out.add(d.code + " — " + d.text + " (" + when + ")");
        }
        return out;
    }

    @Override
    public List<String> readDtc() throws IOException {
        prepareDtc();
        Map<Integer, Integer> values = new HashMap<>();
        for (int[] chunk : dtcChunks) {
            byte[] raw = ssm.read(chunk, Ssm.ECU);
            if (raw == null) {
                gap();
                raw = ssm.read(chunk, Ssm.ECU);
            }
            if (raw == null) throw new IOException("ЭБУ не ответил на запрос кодов");
            for (int i = 0; i < chunk.length; i++) values.put(chunk[i], raw[i] & 0xFF);
            gap();
        }
        return decodeDtc(values);
    }

    @Override
    public List<String> dtcStep() throws IOException {
        prepareDtc();
        if (dtcChunks.isEmpty()) return null;
        if (scanAt == 0 && scanDoneAt != 0 && System.currentTimeMillis() - scanDoneAt < SCAN_PAUSE_MS) return null;
        int[] chunk = dtcChunks.get(scanAt);
        byte[] raw = ssm.read(chunk, Ssm.ECU);
        gap();
        if (raw == null) return null; // эта порция не прочиталась — попробуем её же на следующем цикле
        for (int i = 0; i < chunk.length; i++) scanValues.put(chunk[i], raw[i] & 0xFF);
        scanAt++;
        if (scanAt < dtcChunks.size()) return null;
        scanAt = 0;
        scanDoneAt = System.currentTimeMillis();
        List<String> result = decodeDtc(scanValues);
        scanValues.clear();
        return result;
    }

    @Override
    public boolean clearDtc() throws IOException {
        return ssm.write(0x60, 0x40, Ssm.ECU) == 0x40;
    }

    @Override
    public String clearWarning() {
        return "На Subaru сброс стирает не только коды ошибок, но и накопленные ЭБУ настройки "
                + "(топливные коррекции, обучение холостого хода) — первые поездки мотор будет учиться заново. "
                + "Делайте сброс на стоящей машине: зажигание включено, двигатель заглушён. "
                + "Коды исчезнут после того, как зажигание побудет выключенным несколько секунд.";
    }

    // ---------- проверка машины по полному справочнику ----------

    /**
     * Сколько адресов просим за один запрос. В пакете SSM длина тела — один байт, по три байта на
     * адрес, поэтому физический предел около восьмидесяти; берём с запасом, чтобы не ловить обрывы
     * на длинных ответах.
     */
    private static final int SCAN_BATCH = 48;
    /** Пауза между двумя проходами: за неё живое показание успевает измениться. */
    private static final long SCAN_GAP_MS = 700;

    public String romId() {
        return romId;
    }

    /**
     * Бит возможностей. Байты нумеруются с восьмого (так в определениях RomRaider и в FreeSSM),
     * поэтому индекс в массиве — номер байта минус восемь. Если бита у записи нет, считаем, что
     * параметр есть: лучше показать его со состоянием «не отвечает», чем молча спрятать.
     */
    private static boolean capOk(byte[] c, int capByte, int bit) {
        if (capByte < 0 || bit < 0) return true;
        int idx = capByte - 8;
        return idx >= 0 && idx < c.length && ((c[idx] >> bit) & 1) == 1;
    }

    private byte[] capsFor(int target) {
        return (target & SsmDefs.TCU) != 0 && (target & SsmDefs.ECU) == 0 ? tcuCaps : caps;
    }

    /**
     * Склеивает прочитанные байты параметра в одно сырое число (старший байт первым). Для
     * расширенных параметров, помеченных в определении как float, четыре байта — это число с
     * плавающей точкой IEEE-754: ЭБУ так и держит их в памяти.
     */
    private static double raw(int[] bytes, boolean asFloat) {
        long v = 0;
        for (int b : bytes) v = (v << 8) | (b & 0xFF);
        if (asFloat && bytes.length == 4) return Float.intBitsToFloat((int) v);
        return v;
    }

    private static boolean allOnes(int[] bytes) {
        for (int b : bytes) if ((b & 0xFF) != 0xFF) return false;
        return bytes.length > 0;
    }

    /** Один проход по списку адресов пачками. null в значении — блок не ответил на эту пачку. */
    private Integer[] readMany(List<Integer> addrs, int dest, int[] readCounter) throws IOException {
        Integer[] out = new Integer[addrs.size()];
        for (int from = 0; from < addrs.size(); from += SCAN_BATCH) {
            int to = Math.min(addrs.size(), from + SCAN_BATCH);
            int[] batch = new int[to - from];
            for (int i = from; i < to; i++) batch[i - from] = addrs.get(i);
            byte[] got = ssm.read(batch, dest);
            readCounter[0] += batch.length;
            if (got != null) {
                for (int i = 0; i < batch.length && i < got.length; i++) out[from + i] = got[i] & 0xFF;
            }
            gap();
        }
        return out;
    }

    /**
     * Опрашивает всё, что машина объявила своим, и возвращает состояние каждой записи справочника.
     * Делает два прохода с паузой — только так отличается «параметр стоит на месте» от «параметр
     * живой»: по одному замеру скорость на стоянке и неработающий датчик выглядят одинаково.
     */
    public SsmScan scan(SsmDefs.Pack p) throws IOException {
        long started = System.currentTimeMillis();
        SsmScan out = new SsmScan();
        out.romId = romId;
        out.source = p.source;
        int[] reads = {0};

        // 1. Раскладываем поддержанные записи по адресам, отдельно двигатель и коробка.
        List<SsmDefs.Def> want = new ArrayList<>();
        List<Integer> ecuAddrs = new ArrayList<>(), tcuAddrs = new ArrayList<>();
        List<int[]> slots = new ArrayList<>();   // {0 — ЭБУ или 1 — АКПП, место первого байта}
        for (SsmDefs.Def d : p.params) {
            if (d.derived()) continue;
            if (!capOk(capsFor(d.target), d.capByte, d.capBit)) continue;
            boolean toTcu = (d.target & SsmDefs.ECU) == 0;
            if (toTcu && tcuCaps == null) continue;
            List<Integer> dst = toTcu ? tcuAddrs : ecuAddrs;
            slots.add(new int[]{toTcu ? 1 : 0, dst.size()});
            for (int k = 0; k < d.len; k++) dst.add(d.addr + k);
            want.add(d);
        }
        // Переключатели: у каждого свой байт, одинаковые байты читаем один раз.
        List<SsmDefs.Sw> wantSw = new ArrayList<>();
        List<Integer> swSlots = new ArrayList<>();
        for (SsmDefs.Sw w : p.switches) {
            if (w.addr < 0 || w.bit < 0) continue;
            if (!capOk(caps, w.capByte, w.bit)) continue;
            int at = ecuAddrs.indexOf(w.addr);
            if (at < 0) {
                at = ecuAddrs.size();
                ecuAddrs.add(w.addr);
            }
            swSlots.add(at);
            wantSw.add(w);
        }
        // Расширенные — всегда у двигателя, бита возможностей у них нет: отбор был по ROM ID.
        List<SsmDefs.Def> wantExt = new ArrayList<>();
        List<Integer> extSlots = new ArrayList<>();
        for (SsmDefs.Def d : p.extended) {
            if (d.addr < 0) continue;
            extSlots.add(ecuAddrs.size());
            for (int k = 0; k < d.len; k++) ecuAddrs.add(d.addr + k);
            wantExt.add(d);
        }
        log.add("проверка машины: адресов ЭБУ " + ecuAddrs.size() + ", АКПП " + tcuAddrs.size());

        // 2. Два прохода.
        Integer[] e1 = readMany(ecuAddrs, Ssm.ECU, reads);
        Integer[] t1 = tcuAddrs.isEmpty() ? new Integer[0] : readMany(tcuAddrs, Ssm.TCU, reads);
        try {
            Thread.sleep(SCAN_GAP_MS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException();
        }
        Integer[] e2 = readMany(ecuAddrs, Ssm.ECU, reads);
        Integer[] t2 = tcuAddrs.isEmpty() ? new Integer[0] : readMany(tcuAddrs, Ssm.TCU, reads);

        // 3. Складываем ответы в состояния.
        for (int i = 0; i < want.size(); i++) {
            SsmDefs.Def d = want.get(i);
            int[] slot = slots.get(i);
            Integer[] a = slot[0] == 1 ? t1 : e1, b = slot[0] == 1 ? t2 : e2;
            out.params.add(row(d, a, b, slot[1], false));
        }
        for (SsmDefs.Def d : p.params) {
            // расчётные (расход на сотню из скорости и расхода воздуха) считаются из других
            // параметров, а не читаются с адреса — их в список проверки не ставим вовсе
            if (d.derived()) continue;
            if (capOk(capsFor(d.target), d.capByte, d.capBit)
                    && !((d.target & SsmDefs.ECU) == 0 && tcuCaps == null)) continue;
            out.params.add(new SsmScan.Row(d.id, d.name, d.unit, d.about,
                    SsmScan.ABSENT, Double.NaN, false, false, false, d.dec()));
        }
        for (int i = 0; i < wantSw.size(); i++) {
            SsmDefs.Sw w = wantSw.get(i);
            int at = swSlots.get(i);
            Integer v1 = at < e1.length ? e1[at] : null, v2 = at < e2.length ? e2[at] : null;
            int st;
            boolean on = false;
            if (v1 == null && v2 == null) {
                st = SsmScan.SILENT;
            } else {
                int v = v2 != null ? v2 : v1;
                on = ((v >> w.bit) & 1) == 1;
                boolean changed = v1 != null && v2 != null
                        && (((v1 >> w.bit) & 1) != ((v2 >> w.bit) & 1));
                st = changed || on ? SsmScan.DATA : SsmScan.IDLE;
            }
            out.switches.add(new SsmScan.Row(w.id, w.name, "", "", st, Double.NaN, on, true, false, 0));
        }
        for (SsmDefs.Sw w : p.switches) {
            if (w.addr >= 0 && w.bit >= 0 && capOk(caps, w.capByte, w.bit)) continue;
            out.switches.add(new SsmScan.Row(w.id, w.name, "", "",
                    SsmScan.ABSENT, Double.NaN, false, true, false, 0));
        }
        for (int i = 0; i < wantExt.size(); i++) {
            out.extended.add(row(wantExt.get(i), e1, e2, extSlots.get(i), true));
        }

        out.reads = reads[0];
        out.tookMs = System.currentTimeMillis() - started;
        log.add("проверка машины закончена: " + out.summary());
        return out;
    }

    /** Состояние одной числовой записи по двум проходам. */
    private static SsmScan.Row row(SsmDefs.Def d, Integer[] a, Integer[] b, int at, boolean ext) {
        int[] r1 = new int[d.len], r2 = new int[d.len];
        boolean have1 = true, have2 = true;
        for (int k = 0; k < d.len; k++) {
            Integer x = at + k < a.length ? a[at + k] : null;
            Integer y = at + k < b.length ? b[at + k] : null;
            if (x == null) have1 = false;
            else r1[k] = x;
            if (y == null) have2 = false;
            else r2[k] = y;
        }
        if (!have1 && !have2) {
            return new SsmScan.Row(d.id, d.name, d.unit, d.about, SsmScan.SILENT,
                    Double.NaN, false, false, ext, d.dec());
        }
        int[] last = have2 ? r2 : r1;
        if (allOnes(last)) {
            return new SsmScan.Row(d.id, d.name, d.unit, d.about, SsmScan.SILENT,
                    Double.NaN, false, false, ext, d.dec());
        }
        double v = SsmDefs.value(d.expr, raw(last, d.asFloat));
        boolean moved = have1 && have2 && raw(r1, d.asFloat) != raw(r2, d.asFloat);
        int st = moved || raw(last, d.asFloat) != 0 ? SsmScan.DATA : SsmScan.IDLE;
        return new SsmScan.Row(d.id, d.name, d.unit, d.about, st, v, false, false, ext, d.dec());
    }

    @Override
    public void close() {
        if (op != null) op.close();
    }

    /**
     * Перебор адресов блоков на K-line (SSM «знакомство», BF) — безопасно: только чтение, ничего не пишет.
     * Официальных адресов для АБС/подушек/кузова в SSM2 не документировано (известны лишь 0x10 — ЭБУ двигателя
     * и 0x18 — АКПП), поэтому ищем подряд по всем возможным адресам — так находили блоки и другие проекты
     * (FreeSSM/RomRaider), когда документации не было. Адрес 0xF0 пропускаем — это адрес самого диагностического
     * инструмента, его занимать нельзя.
     */
    @Override
    public List<String> probeUnits() throws IOException {
        List<String> found = new ArrayList<>();
        for (int addr = 0x01; addr <= 0xFE; addr++) {
            if (addr == 0xF0) continue;
            byte[] d;
            try {
                // 4800 бод — даже у уже известного ЭБУ полный ответ на BF идёт 150-250 мс (реально замерено
                // в журнале обмена: 201-255 мс), короткий таймаут давал ложные "нет ответа" на рабочих блоках
                d = ssm.init(addr, 600);
            } catch (IOException e) {
                throw e; // связь оборвалась совсем — дальше перебирать бессмысленно
            }
            if (d == null) continue;
            String tag = addr == Ssm.ECU ? " (уже известный ЭБУ двигателя)"
                    : addr == Ssm.TCU ? " (уже известный блок АКПП)" : "";
            found.add(String.format("0x%02X%s — ответил: %s", addr, tag, TraceLog.hex(d)));
        }
        return found;
    }

    /** Температура масла 4EAT по старому адресу 0x49 (таблица FreeSSM: сырое значение → °C). */
    private static final int[] ATF_TABLE = {
            -60, -60, -51, -45, -40, -37, -34, -31, -29, -27, -25, -23, -22, -20, -19, -17,
            -16, -15, -14, -13, -12, -10, -9, -9, -8, -7, -6, -5, -4, -3, -2, -2,
            -1, 0, 1, 1, 2, 3, 3, 4, 5, 5, 6, 7, 7, 8, 8, 9,
            10, 10, 11, 11, 12, 12, 13, 13, 14, 15, 15, 16, 16, 17, 17, 18,
            18, 19, 19, 20, 20, 21, 21, 22, 22, 23, 23, 23, 24, 24, 25, 25,
            26, 26, 27, 27, 28, 28, 29, 29, 29, 30, 30, 31, 31, 32, 32, 33,
            33, 33, 34, 34, 35, 35, 36, 36, 37, 37, 37, 38, 38, 39, 39, 40,
            40, 41, 41, 41, 42, 42, 43, 43, 44, 44, 45, 45, 45, 46, 46, 47,
            47, 48, 48, 49, 49, 50, 50, 50, 51, 51, 52, 52, 53, 53, 54, 54,
            55, 55, 56, 56, 57, 57, 58, 58, 59, 59, 60, 60, 61, 61, 62, 62,
            63, 63, 64, 65, 65, 66, 66, 67, 67, 68, 68, 69, 70, 70, 71, 71,
            72, 73, 73, 74, 75, 75, 76, 77, 77, 78, 79, 79, 80, 81, 81, 82,
            83, 84, 84, 85, 86, 87, 88, 88, 89, 90, 91, 92, 93, 94, 95, 96,
            97, 98, 99, 100, 101, 102, 103, 104, 105, 107, 108, 109, 110, 112, 113, 115,
            116, 118, 119, 121, 123, 125, 127, 129, 131, 133, 135, 138, 140, 143, 146, 149,
            152, 156, 159, 164, 168, 173, 179, 186, 193, 202, 212, 225, 241, 264, 300, 373,
    };
}
