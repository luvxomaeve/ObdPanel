package ru.obdpanel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;

/**
 * Протокол Subaru Select Monitor (SSM2) по K-линии.
 * Запрос: 80 <кому> F0 <длина> <команда…> <контрольная сумма>, ответ: 80 F0 <от кого> <длина> <данные…> <сумма>.
 * Команды: BF — знакомство (ответ FF + идентификаторы + биты возможностей), A8 00 <адрес:3>… — чтение
 * байтов памяти (ответ E8 + по байту на адрес), B8 <адрес:3> <значение> — запись байта (ответ F8).
 *
 * Адреса, формулы и порядок работы взяты из проекта Subaru SSM Dashboard
 * (github.com/surtaeff/subaru-ssm-dashboard, GPL-3.0), а в нём — из RomRaider и FreeSSM.
 */
public class Ssm {
    public static final int ECU = 0x10;
    public static final int TCU = 0x18;

    public interface Line {
        void send(byte[] packet) throws IOException;
    }

    private final Line line;
    private final TraceLog log;
    private final ByteArrayOutputStream inbox = new ByteArrayOutputStream();

    public Ssm(Line line, TraceLog log) {
        this.line = line;
        this.log = log;
    }

    /** Байты, принятые с K-линии (вместе с эхом наших запросов или без него). */
    public void feed(byte[] data) {
        synchronized (inbox) {
            if (inbox.size() > 8192) inbox.reset();
            inbox.write(data, 0, data.length);
        }
    }

    public static byte checksum(byte[] b, int n) {
        int s = 0;
        for (int i = 0; i < n; i++) s += b[i] & 0xFF;
        return (byte) s;
    }

    public static byte[] packet(int dest, byte[] body) {
        byte[] p = new byte[body.length + 5];
        p[0] = (byte) 0x80;
        p[1] = (byte) dest;
        p[2] = (byte) 0xF0;
        p[3] = (byte) body.length;
        System.arraycopy(body, 0, p, 4, body.length);
        p[p.length - 1] = checksum(p, p.length - 1);
        return p;
    }

    /** Ищет в принятом целый ответ блока dest с верной суммой; эхо запроса (80 dest F0) пропускается само. */
    static byte[] findAnswer(byte[] all, int dest) {
        for (int i = 0; i + 5 <= all.length; i++) {
            if (all[i] != (byte) 0x80 || all[i + 1] != (byte) 0xF0 || (all[i + 2] & 0xFF) != dest) continue;
            int n = all[i + 3] & 0xFF;
            int total = 5 + n;
            if (all.length - i < total) continue; // ответ ещё идёт (или это не заголовок)
            byte[] frame = Arrays.copyOfRange(all, i, i + total);
            if (checksum(frame, total - 1) != frame[total - 1]) continue;
            return Arrays.copyOfRange(frame, 4, 4 + n);
        }
        return null;
    }

    /** Отправляет команду и ждёт ответ блока; null — блок промолчал. */
    public synchronized byte[] exchange(int dest, byte[] body, long timeoutMs) throws IOException {
        byte[] packet = packet(dest, body);
        synchronized (inbox) {
            inbox.reset();
        }
        log.add("TX " + TraceLog.hex(packet));
        line.send(packet);
        long deadline = System.currentTimeMillis() + timeoutMs;
        byte[] all = new byte[0];
        while (System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(8);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
            synchronized (inbox) {
                all = inbox.toByteArray();
            }
            byte[] answer = findAnswer(all, dest);
            if (answer != null) {
                log.add("RX " + TraceLog.hex(all));
                return answer;
            }
        }
        log.add("нет ответа, принято " + all.length + " байт: " + TraceLog.hex(Arrays.copyOf(all, Math.min(all.length, 48))));
        return null;
    }

    /** Знакомство с блоком: возвращает ответ целиком (FF, 3 байта SSM ID, 5 байт ROM ID, биты возможностей). */
    public byte[] init(int dest) throws IOException {
        return init(dest, 2000);
    }

    /** То же самое, но с коротким таймаутом — для перебора множества адресов при поиске блоков. */
    public byte[] init(int dest, long timeoutMs) throws IOException {
        byte[] d = exchange(dest, new byte[]{(byte) 0xBF}, timeoutMs);
        if (d == null || d.length < 1 || d[0] != (byte) 0xFF) return null;
        return d;
    }

    /** Читает по одному байту с каждого адреса; null, если блок не ответил как надо. */
    public byte[] read(int[] addrs, int dest) throws IOException {
        byte[] body = new byte[2 + addrs.length * 3];
        body[0] = (byte) 0xA8;
        for (int i = 0; i < addrs.length; i++) {
            body[2 + i * 3] = (byte) (addrs[i] >> 16);
            body[3 + i * 3] = (byte) (addrs[i] >> 8);
            body[4 + i * 3] = (byte) addrs[i];
        }
        byte[] d = exchange(dest, body, 2000);
        if (d == null || d.length != 1 + addrs.length || d[0] != (byte) 0xE8) return null;
        return Arrays.copyOfRange(d, 1, d.length);
    }

    /** Записывает байт; возвращает значение, которое блок подтвердил, или -1. */
    public int write(int addr, int value, int dest) throws IOException {
        byte[] body = {(byte) 0xB8, (byte) (addr >> 16), (byte) (addr >> 8), (byte) addr, (byte) value};
        byte[] d = exchange(dest, body, 2000);
        if (d == null || d.length < 2 || d[0] != (byte) 0xF8) return -1;
        return d[1] & 0xFF;
    }
}
