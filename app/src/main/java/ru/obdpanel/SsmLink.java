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
    /** Поправочный множитель для наддува — см. комментарий у места применения в poll(). */
    private static final double BOOST_SCALE = 2.0;
    /** Отдельный, более плавный множитель для разрежения (MAP ниже ATM) — см. комментарий у poll(). */
    private static final double VACUUM_SCALE = 0.4;
    /** Подстраховка на случай шумных/выбивающихся показаний — глубже этого не показываем. */
    private static final double BOOST_VACUUM_FLOOR = -0.6;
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
    /** Не null во время sniffCan() — тогда слушатель адаптера также копит кадры CAN сюда. */
    private volatile Map<Integer, Integer> canCounts;
    private volatile Map<Integer, byte[]> canLast;
    private volatile Map<Integer, List<String>> canHistory;
    private volatile long canSniffStartedAt;
    /**
     * ID, по которым при sniffCan() дополнительно копим историю изменений (не только последний кадр) —
     * по открытым источникам реверс-инжиниринга CAN-шины Subaru это кандидаты на ЭБУ/АКПП/АБС-VDC:
     * 0x410-0x412 ЭБУ, 0x420-0x422 АКПП, 0x501/0x511-0x514 АБС/VDC/кузов, 0x070 курсовая устойчивость.
     * Подтверждено прослушиванием на этой машине (все нашлись) — см. docs/can-bus-notes.md.
     */
    private static final java.util.Set<Integer> CAN_WATCH = new java.util.HashSet<>(java.util.Arrays.asList(
            0x410, 0x411, 0x412, 0x420, 0x421, 0x422, 0x501, 0x511, 0x512, 0x513, 0x514, 0x070));
    private static final int CAN_HISTORY_MAX = 12;

    public SsmLink(PortOpener opener, DtcSource dtcSource, TraceLog log) {
        this.opener = opener;
        this.dtcSource = dtcSource;
        this.log = log;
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
            else if (protocol == OpenPort2.CAN && data.length >= 4) onCanFrame(data);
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
        // Та же поправка ×2, что и для наддува ниже — регистр MAP тот же самый, значит и масштаб тот же.
        if (v.containsKey(MAP)) sink.value(Ids.MAP, v.get(MAP) * BOOST_SCALE);
        // Коррекция ×2 (BOOST_SCALE) подтверждена сравнением с физическим бустметром на ПОЛОЖИТЕЛЬНОМ
        // наддуве (под нагрузкой) — там регистры MAP/ATM, похоже, идут с разрешением ~2 кПа на байт, и
        // разбор реального заезда (журнал от 2026-12-08) подтвердил: формула проходит через ноль плавно,
        // без скачка, когда разрежение переходит в небольшой положительный наддув.
        // На разрежении (закрытый дроссель) эта же крутизна давала физически невозможные значения
        // глубже -1 бар, хотя реальное рабочее разрежение на этом моторе — 0,4-0,5 бар. Судя по тем же
        // реальным журналам, сырой MAP на закрытом дросселе стабильно держится в районе 18-36 (ATM
        // неизменно 150), то есть разница почти не меняется — с множителем ×2 стрелка на разрежении
        // почти всё время стояла бы на жёстком ограничении и "дёргалась" только у порога, что и было
        // похоже на зависание со скачком. Поэтому для разрежения (MAP < ATM) используется отдельный,
        // гораздо более пологий множитель VACUUM_SCALE — он подобран так, чтобы типичное разрежение на
        // холостых (разница около -115) попадало в 0,4-0,5 бар, и при этом стрелка плавно и
        // пропорционально двигается во всём диапазоне разрежения, а не стоит на месте.
        // BOOST_VACUUM_FLOOR оставлен только как страховка от шумных/редких выбросов показаний.
        if (v.containsKey(MAP) && v.containsKey(ATM)) {
            int diff = v.get(MAP) - v.get(ATM);
            double boost = diff >= 0 ? diff * BOOST_SCALE / 100.0 : diff * VACUUM_SCALE / 100.0;
            boost = Math.max(boost, BOOST_VACUUM_FLOOR);
            sink.value(Ids.BOOST, boost);
            if (LOG_BOOST_RAW) {
                Integer thr = v.get(THROTTLE);
                Integer spd = v.get(SPEED);
                log.add(String.format(java.util.Locale.US,
                        "НАДДУВ: об=%.0f скор=%s map=%d атм=%d дросс=%s%% итог=%.3f",
                        rpm, spd == null ? "?" : String.valueOf(spd), v.get(MAP), v.get(ATM),
                        thr == null ? "?" : String.valueOf(Math.round(thr * 100.0 / 255.0)),
                        boost));
            }
        } else if (v.containsKey(BOOST)) {
            double boost = (v.get(BOOST) - 128) * BOOST_SCALE / 100.0;
            sink.value(Ids.BOOST, Math.max(boost, BOOST_VACUUM_FLOOR));
            if (LOG_BOOST_RAW) {
                log.add(String.format(java.util.Locale.US,
                        "НАДДУВ: об=%.0f рег=%d до_огр=%.3f после_огр=%.3f",
                        rpm, v.get(BOOST), boost, Math.max(boost, BOOST_VACUUM_FLOOR)));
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

    /**
     * Слушатель OpenPort2 вызывает это для каждого «сырого» CAN-кадра во время sniffCan(). Копим счётчик
     * кадров и последние данные по каждому ID шины — ничего не передаём в ответ, чистое прослушивание.
     */
    private void onCanFrame(byte[] data) {
        Map<Integer, Integer> counts = canCounts;
        Map<Integer, byte[]> last = canLast;
        if (counts == null || last == null) return; // сейчас не идёт прослушивание — игнорируем
        int id = ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16) | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
        byte[] payload = java.util.Arrays.copyOfRange(data, 4, data.length);
        synchronized (this) {
            Integer c = counts.get(id);
            counts.put(id, c == null ? 1 : c + 1);
            last.put(id, payload);
            Map<Integer, List<String>> hist = canHistory;
            if (hist != null && CAN_WATCH.contains(id)) {
                List<String> h = hist.get(id);
                if (h == null) {
                    h = new ArrayList<>();
                    hist.put(id, h);
                }
                // записываем только когда данные реально поменялись — так в выборку попадают именно
                // моменты изменения (торможение, руление), а не сотни одинаковых кадров подряд
                String hex = TraceLog.hex(payload);
                if (h.isEmpty() || !h.get(h.size() - 1).endsWith(hex)) {
                    if (h.size() < CAN_HISTORY_MAX) {
                        long t = System.currentTimeMillis() - canSniffStartedAt;
                        h.add(t + "мс: " + hex);
                    }
                }
            }
        }
    }

    /**
     * «Сырое» прослушивание CAN-шины (без диагностических запросов — только слушаем, что едет само) на
     * durationMs миллисекунд. Нужно, чтобы вычислить реальные ID блоков (например АБС), для которых в SSM2
     * нет документированных адресов — официальные адреса существуют только для ЭБУ двигателя и АКПП.
     * Поддерживается только на адаптерах с CAN (OpenPort2); для ELM327/OBD-II — см. ElmLink.sniffCan().
     */
    public List<String> sniffCan(long durationMs) throws IOException {
        Map<Integer, Integer> counts = new HashMap<>();
        Map<Integer, byte[]> last = new HashMap<>();
        Map<Integer, List<String>> history = new HashMap<>();
        canCounts = counts;
        canLast = last;
        canHistory = history;
        canSniffStartedAt = System.currentTimeMillis();
        try {
            op.openCan(500000);
            try {
                Thread.sleep(durationMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } finally {
            op.closeCan();
            canCounts = null;
            canLast = null;
            canHistory = null;
        }
        List<Integer> ids = new ArrayList<>(counts.keySet());
        java.util.Collections.sort(ids, (a, b) -> counts.get(b) - counts.get(a)); // по убыванию числа кадров
        List<String> result = new ArrayList<>();
        for (int id : ids) {
            result.add(String.format("0x%03X — %d кадр(ов), последние данные: %s",
                    id, counts.get(id), TraceLog.hex(last.get(id))));
            List<String> h = history.get(id);
            if (h != null && h.size() > 1) { // 1 запись = данные вообще не менялись, неинтересно
                result.add("    история изменений (" + id2name(id) + "): " + String.join("; ", h));
            }
        }
        return result;
    }

    /** Подпись-подсказка для ID из CAN_WATCH — чтобы в журнале сразу было видно, что мы подозреваем. */
    private static String id2name(int id) {
        switch (id) {
            case 0x410: case 0x411: case 0x412: return "подозреваем ЭБУ";
            case 0x420: case 0x421: case 0x422: return "подозреваем АКПП";
            case 0x501: case 0x511: case 0x512: case 0x513: case 0x514: return "подозреваем АБС/VDC";
            case 0x070: return "подозреваем курсовую устойчивость (yaw)";
            default: return "";
        }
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
