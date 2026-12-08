package ru.obdpanel;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Tactrix OpenPort 2.0 и его клоны (USB 0403:CC4B/CC4C/CC4D, CDC-ACM).
 *
 * Адаптер говорит строковым ASCII-протоколом: «ato…» открывает канал, «att…» передаёт, «atf…» ставит
 * фильтр приёма; каждая команда заканчивается порядковым номером, который возвращается в ответе
 * («aro <seq>» / «are <код> <seq>»). Принятые с шины данные идут в том же потоке двоичными записями
 * 'a' 'r' <цифра протокола> <длина> <RxStatus> [<метка времени:4>] <данные…>.
 *
 * Перенесено на Java из проекта Subaru SSM Dashboard (github.com/surtaeff/subaru-ssm-dashboard, GPL-3.0),
 * формат обмена там взят из github.com/roffe/libj2534_openport2.
 */
public class OpenPort2 {
    public static final int VID = 0x0403;
    public static final int[] PIDS = {0xCC4B, 0xCC4C, 0xCC4D};
    public static final int ISO9141 = 3;
    /** Протокол J2534 "CAN" (сырой CAN 2.0, без ISO-TP) — используется только для прослушивания шины. */
    public static final int CAN = 5;

    /** Последовательный порт адаптера. */
    public interface Port {
        void write(byte[] data) throws IOException;

        /** До buf.length байт за timeoutMs; 0, если ничего не пришло. */
        int read(byte[] buf, int timeoutMs) throws IOException;

        void close();
    }

    public interface FrameListener {
        void onFrame(int protocol, int rxStatus, byte[] data);
    }

    /** Ответ «are <код>»: адаптер отказался выполнять команду. */
    public static class AdapterError extends IOException {
        public final int code;

        AdapterError(int code, String cmd) {
            super("OpenPort: ошибка " + code + " на «" + cmd + "»");
            this.code = code;
        }
    }

    private final Port port;
    private final TraceLog log;
    private final Object parseLock = new Object();
    private final LinkedBlockingQueue<String> replies = new LinkedBlockingQueue<>();
    private byte[] buf = new byte[8192];
    private int len;
    private int seq;
    private Thread reader;
    private volatile boolean running;
    private volatile IOException ioError;
    private volatile FrameListener listener;
    public String firmware = "";
    /** Напряжение на 16-м контакте OBD, мВ, или -1. */
    public int vbatt = -1;

    public OpenPort2(Port port, TraceLog log) {
        this.port = port;
        this.log = log;
    }

    public void setListener(FrameListener l) {
        listener = l;
    }

    public void open() throws IOException {
        running = true;
        reader = new Thread(() -> {
            byte[] tmp = new byte[4096];
            try {
                while (running) {
                    int n = port.read(tmp, 200);
                    if (n > 0) feed(tmp, n);
                }
            } catch (IOException e) {
                if (running) ioError = e;
            }
        }, "openport-reader");
        reader.setDaemon(true);
        reader.start();

        // сбрасываем недописанную команду прошлого сеанса и убеждаемся, что это OpenPort
        port.write(ascii("\r\n"));
        pause(80);
        replies.clear();
        String id = command("ati", null, 1500);
        int colon = id.indexOf(':');
        firmware = colon >= 0 ? id.substring(colon + 1).trim() : id;
        command("ata", null, 1500); // закрыть каналы, оставленные другой программой
        try {
            String[] p = command("atr 16", null, 1500).trim().split(" +");
            if (p.length > 2) {
                vbatt = Integer.parseInt(p[2]);
                log.add(String.format(java.util.Locale.US, "OpenPort: на 16-м контакте %.1f В", vbatt / 1000.0));
            }
        } catch (Exception ignored) {
        }
    }

    public void close() {
        try {
            command("ata", null, 600);
        } catch (Exception ignored) {
        }
        running = false;
        port.close();
    }

    /** Отправляет «<cmd> <seq>\r\n» (+ двоичные данные) и возвращает строку ответа; на «are» бросает ошибку. */
    public synchronized String command(String cmd, byte[] payload, long timeoutMs) throws IOException {
        IOException err = ioError;
        if (err != null) throw err;
        seq = seq >= 0xFFFF ? 1 : seq + 1;
        int my = seq;
        byte[] line = ascii(cmd + " " + my + "\r\n");
        byte[] out = line;
        if (payload != null) {
            out = Arrays.copyOf(line, line.length + payload.length);
            System.arraycopy(payload, 0, out, line.length, payload.length);
        }
        log.add(">> " + cmd + " " + my + (payload != null ? " + " + TraceLog.hex(payload) : ""));
        port.write(out);
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) throw new IOException("OpenPort: нет ответа на «" + cmd + "»");
            String r;
            try {
                r = replies.poll(left, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new java.io.InterruptedIOException();
            }
            if (r == null) continue;
            log.add("<< " + r);
            if (r.startsWith("ari")) {
                if (cmd.equals("ati")) return r;
                continue;
            }
            if (r.length() < 3) continue;
            String[] parts = r.substring(3).trim().split(" +");
            int last;
            try {
                last = Integer.parseInt(parts[parts.length - 1]);
            } catch (NumberFormatException e) {
                continue;
            }
            if (last != my) continue; // запоздавший ответ на прошлую команду
            if (r.charAt(2) == 'e') {
                int code = -1;
                try {
                    code = Integer.parseInt(parts[0]);
                } catch (NumberFormatException ignored) {
                }
                throw new AdapterError(code, cmd);
            }
            return r;
        }
    }

    // ---- разбор потока (в потоке чтения USB) ----

    void feed(byte[] data, int n) {
        synchronized (parseLock) {
            if (len + n > buf.length) buf = Arrays.copyOf(buf, Math.max(buf.length * 2, len + n));
            System.arraycopy(data, 0, buf, len, n);
            len += n;
            parse();
        }
    }

    private void parse() {
        int pos = 0;
        while (true) {
            int i = pos;
            while (i + 1 < len && !(buf[i] == 'a' && buf[i + 1] == 'r')) i++;
            if (i + 1 >= len) {
                pos = (len > 0 && buf[len - 1] == 'a') ? len - 1 : len;
                break;
            }
            if (i + 2 >= len) {
                pos = i;
                break;
            }
            char c = (char) (buf[i + 2] & 0xFF);
            if (c >= '1' && c <= '6') {
                if (i + 3 >= len) {
                    pos = i;
                    break;
                }
                int n = buf[i + 3] & 0xFF;
                if (i + 4 + n > len) {
                    pos = i;
                    break;
                }
                if (n >= 1) {
                    int status = buf[i + 4] & 0xFF;
                    boolean kline = c - '0' == ISO9141;
                    byte[] payload = null;
                    if (kline) {
                        // записи K-линии идут без метки времени; n = 5 с флагами начала/конца — только индикация
                        if (!(n == 5 && (status & 0xC0) != 0)) payload = Arrays.copyOfRange(buf, i + 5, i + 4 + n);
                    } else if (n >= 5) {
                        payload = Arrays.copyOfRange(buf, i + 9, i + 4 + n);
                    }
                    FrameListener l = listener;
                    if (payload != null && l != null) {
                        try {
                            l.onFrame(c - '0', status, payload);
                        } catch (RuntimeException ignored) {
                        }
                    }
                }
                pos = i + 4 + n;
            } else {
                int nl = i + 2;
                while (nl < len && buf[nl] != '\n') nl++;
                if (nl >= len) {
                    pos = i;
                    break;
                }
                String s = new String(buf, i, nl - i, java.nio.charset.StandardCharsets.US_ASCII);
                while (s.endsWith("\r")) s = s.substring(0, s.length() - 1);
                replies.offer(s);
                pos = nl + 1;
            }
        }
        if (pos > 0) {
            System.arraycopy(buf, pos, buf, 0, len - pos);
            len -= pos;
        }
    }

    // ---- канал K-линии для SSM (ISO9141, 4800 бод), как его настраивает RomRaider ----

    public void openKLine() throws IOException {
        command("ato" + ISO9141 + " 512 4800 0", null, 1500); // 0x200 = без контрольной суммы, её считает SSM
        // P1_MAX, P3_MIN, P4_MIN, LOOPBACK, PARITY (нет), DATA_BITS (8)
        int[][] params = {{7, 1}, {10, 1}, {12, 0}, {3, 1}, {22, 0}, {32, 0}};
        for (int[] p : params) {
            try {
                command("ats" + ISO9141 + " " + p[0] + " " + p[1], null, 1500);
            } catch (AdapterError ignored) {
            }
        }
        command("atf" + ISO9141 + " 1 1 1", new byte[]{0, 0}, 1500); // пропускать всё
    }

    public void sendKLine(byte[] packet) throws IOException {
        command("att" + ISO9141 + " " + packet.length + " 0 1000000", packet, 2500);
    }

    // ---- сырой канал CAN (протокол 5, J2534 "CAN") — только прослушивание, без ISO-TP ----

    /**
     * Открывает CAN-канал на заданной скорости (обычно 500000 для HS-CAN диагностической шины) и ставит
     * фильтр «пропускать все ID» — нужно только для поиска/прослушивания шины, ничего не передаёт.
     */
    public void openCan(int baudBps) throws IOException {
        command("ato" + CAN + " 0 " + baudBps + " 0", null, 1500);
        // atf<канал> <тип фильтра=PASS> <TxFlags> <длина ID=4> + маска(4 нуля) + образец(4 нуля) = пропускать всё
        command("atf" + CAN + " 1 0 4", new byte[8], 1500);
    }

    public void closeCan() {
        try {
            command("atc" + CAN, null, 1000);
        } catch (Exception ignored) {
        }
    }

    private static byte[] ascii(String s) {
        try {
            return s.getBytes("US-ASCII");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void pause(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException();
        }
    }

    public static boolean matches(int vid, int pid) {
        if (vid != VID) return false;
        for (int p : PIDS) if (p == pid) return true;
        return false;
    }
}
