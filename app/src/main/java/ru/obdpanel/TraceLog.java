package ru.obdpanel;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Журнал обмена с адаптером, чтобы его можно было сохранить и прислать.
 * Начало сеанса (подключение, знакомство с ЭБУ) хранится всегда, дальше — только последние строки.
 */
public class TraceLog {
    private static final int HEAD = 800, TAIL = 3000;
    private final List<String> head = new ArrayList<>();
    private final ArrayDeque<String> tail = new ArrayDeque<>();
    private final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private long dropped;

    public synchronized void add(String s) {
        String line = fmt.format(new Date()) + " " + s;
        if (head.size() < HEAD) {
            head.add(line);
            return;
        }
        tail.addLast(line);
        while (tail.size() > TAIL) {
            tail.removeFirst();
            dropped++;
        }
    }

    public synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        for (String l : head) sb.append(l).append('\n');
        if (dropped > 0) sb.append("… пропущено строк: ").append(dropped).append(" …\n");
        for (String l : tail) sb.append(l).append('\n');
        return sb.toString();
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 3);
        for (int i = 0; i < b.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.US, "%02X", b[i] & 0xFF));
        }
        return sb.toString();
    }
}
