package ru.obdpanel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Протокол ELM327: AT-команды, запрос PID (режим 01), чтение и сброс ошибок (03/04). */
public class Elm327 {
    private final Transport t;
    private final long[] supported = new long[3]; // маски PID 01-20, 21-40, 41-60
    private boolean can = true;

    public Elm327(Transport t) {
        this.t = t;
    }

    /** Отправляет команду и ждёт приглашение '>' от адаптера. */
    public synchronized String cmd(String c, long timeoutMs) throws IOException {
        while (t.read(0) >= 0) {
            // выбрасываем мусор, оставшийся от прошлого ответа
        }
        t.write((c + "\r").getBytes("US-ASCII"));
        StringBuilder sb = new StringBuilder();
        long end = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) throw new IOException("нет ответа от адаптера");
            int b = t.read(left);
            if (b < 0) continue;
            if (b == '>') break;
            if (b != 0) sb.append((char) b);
        }
        return sb.toString();
    }

    public void init() throws IOException {
        try {
            cmd("ATZ", 4000);
        } catch (IOException e) {
            cmd("ATZ", 4000); // некоторые клоны просыпаются со второго раза
        }
        cmd("ATE0", 1500);
        cmd("ATL0", 1500);
        cmd("ATS0", 1500);
        cmd("ATH0", 1500);
        cmd("ATAT1", 1500);
        cmd("ATSP0", 1500);

        byte[] m = null;
        for (int i = 0; i < 3 && m == null; i++) {
            m = parse(cmd("0100", 15000), 0x41, 0x00);
        }
        if (m == null || m.length < 4) {
            throw new IOException("ЭБУ не отвечает — включите зажигание");
        }
        supported[0] = toMask(m);
        if ((supported[0] & 1) != 0) {
            m = parse(cmd("0120", 3000), 0x41, 0x20);
            if (m != null && m.length >= 4) supported[1] = toMask(m);
            if ((supported[1] & 1) != 0) {
                m = parse(cmd("0140", 3000), 0x41, 0x40);
                if (m != null && m.length >= 4) supported[2] = toMask(m);
            }
        }
        String p = clean(cmd("ATDPN", 1500));
        if (p.startsWith("A")) p = p.substring(1);
        if (!p.isEmpty()) {
            char ch = p.charAt(0);
            can = ch >= '6'; // протоколы 6..C — CAN
        }
    }

    private static long toMask(byte[] m) {
        return ((m[0] & 0xFFL) << 24) | ((m[1] & 0xFFL) << 16) | ((m[2] & 0xFFL) << 8) | (m[3] & 0xFFL);
    }

    public boolean isSupported(int pid) {
        if (pid < 1 || pid > 0x60) return false;
        int block = (pid - 1) / 0x20;
        int bit = 32 - (pid - block * 0x20);
        return (supported[block] >> bit & 1) != 0;
    }

    /** Значение PID режима 01 или null, если ЭБУ не ответил. */
    public Double readPid(int pid) throws IOException {
        byte[] d = parse(cmd(String.format(Locale.US, "01%02X", pid), 2500), 0x41, pid);
        return d == null ? null : decode(pid, d);
    }

    /** Напряжение бортсети по данным самого адаптера. */
    public Double readVoltage() throws IOException {
        String r = clean(cmd("ATRV", 1500)).replace("V", "");
        try {
            return Double.parseDouble(r);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Double decode(int pid, byte[] d) {
        if (d.length < 1) return null;
        int a = d[0] & 0xFF;
        int b = d.length > 1 ? d[1] & 0xFF : 0;
        switch (pid) {
            case 0x04:
            case 0x11:
            case 0x2F:
                return a * 100.0 / 255.0;
            case 0x05:
            case 0x0F:
            case 0x5C:
                return a - 40.0;
            case 0x06:
            case 0x07:
                return (a - 128) * 100.0 / 128.0;
            case 0x0B:
            case 0x0D:
                return (double) a;
            case 0x0C:
                return d.length < 2 ? null : (a * 256 + b) / 4.0;
            case 0x0E:
                return a / 2.0 - 64.0;
            case 0x10:
                return d.length < 2 ? null : (a * 256 + b) / 100.0;
            case 0x42:
                return d.length < 2 ? null : (a * 256 + b) / 1000.0;
            default:
                return (double) a;
        }
    }

    private static String clean(String s) {
        return s.replace("\r", "").replace("\n", "").replace(" ", "").toUpperCase(Locale.US).trim();
    }

    private static List<String> lines(String resp) {
        List<String> out = new ArrayList<>();
        for (String l : resp.split("[\r\n]+")) {
            l = l.replace(" ", "").toUpperCase(Locale.US).trim();
            if (!l.isEmpty()) out.add(l);
        }
        return out;
    }

    private static boolean isHex(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.digit(s.charAt(i), 16) < 0) return false;
        }
        return true;
    }

    private static byte[] hex(String s) {
        int n = s.length() / 2;
        byte[] r = new byte[n];
        for (int i = 0; i < n; i++) r[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return r;
    }

    /** Ищет в ответе строку «<режим+0x40><pid>данные» и возвращает байты данных. */
    static byte[] parse(String resp, int respMode, int pid) {
        String prefix = String.format(Locale.US, "%02X%02X", respMode, pid);
        for (String l : lines(resp)) {
            int i = l.indexOf(prefix);
            if (i < 0 || i % 2 != 0) continue;
            String data = l.substring(i + prefix.length());
            if (!isHex(data) && !data.isEmpty()) continue;
            return hex(data);
        }
        return null;
    }

    /** Читает сохранённые коды неисправностей (режим 03). */
    public List<String> readDtc() throws IOException {
        return parseDtc(cmd("03", 8000), can);
    }

    static List<String> parseDtc(String resp, boolean can) {
        List<String> msgs = new ArrayList<>();
        StringBuilder multi = null;
        for (String l : lines(resp)) {
            int colon = l.indexOf(':');
            if (colon == 1) { // кадр многокадрового CAN-ответа: «0:4306…», «1:…»
                String part = l.substring(2);
                if (l.charAt(0) == '0') {
                    if (multi != null) msgs.add(multi.toString());
                    multi = new StringBuilder();
                }
                if (multi != null && isHex(part)) multi.append(part);
                continue;
            }
            if (!isHex(l)) continue; // NO DATA, SEARCHING... и т.п.
            if (l.length() <= 3) continue; // длина многокадрового ответа
            int i = l.indexOf("43");
            if (i >= 0 && i % 2 == 0) msgs.add(l.substring(i));
        }
        if (multi != null) msgs.add(multi.toString());

        List<String> codes = new ArrayList<>();
        for (String m : msgs) {
            if (!m.startsWith("43")) continue;
            String body = m.substring(2);
            if (can) {
                if (body.length() < 2) continue;
                int count = Integer.parseInt(body.substring(0, 2), 16);
                body = body.substring(2);
                if (body.length() > count * 4) body = body.substring(0, count * 4);
            }
            for (int i = 0; i + 4 <= body.length(); i += 4) {
                String c = body.substring(i, i + 4);
                if (c.equals("0000")) continue;
                int a = Integer.parseInt(c.substring(0, 1), 16);
                String code = "PCBU".charAt(a >> 2) + "" + (a & 3) + c.substring(1);
                if (!codes.contains(code)) codes.add(code);
            }
        }
        return codes;
    }

    /** Сбрасывает ошибки и гасит Check Engine (режим 04). */
    public boolean clearDtc() throws IOException {
        return clean(cmd("04", 8000)).contains("44");
    }
}
