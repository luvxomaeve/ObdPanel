package ru.obdpanel;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Имитатор ELM327 + двигателя: позволяет посмотреть приложение без автомобиля. */
public class DemoTransport extends Transport {
    private static final int[] PIDS = {0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x2F, 0x5C};
    private final LinkedBlockingQueue<Integer> rx = new LinkedBlockingQueue<>();
    private final long start = System.currentTimeMillis();
    private boolean hasDtc = true;

    @Override
    public void open() {
    }

    @Override
    public void write(byte[] data) {
        String cmd = new String(data).trim().toUpperCase(Locale.US).replace(" ", "");
        try {
            Thread.sleep(25); // как у настоящего адаптера: ответ приходит не мгновенно
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String resp = respond(cmd);
        String full = "\r" + resp + "\r\r>";
        for (int i = 0; i < full.length(); i++) rx.add((int) full.charAt(i));
    }

    private static String mask(int base) {
        long m = 0;
        for (int p : PIDS) {
            if (p > base && p <= base + 0x20) m |= 1L << (32 - (p - base));
        }
        if (base < 0x40) m |= 1; // есть следующий блок PID
        return String.format(Locale.US, "%08X", m);
    }

    private String respond(String c) {
        double t = (System.currentTimeMillis() - start) / 1000.0;
        if (c.startsWith("AT")) {
            if (c.equals("ATZ")) return "ELM327 v1.5";
            if (c.equals("ATRV")) return String.format(Locale.US, "%.1fV", 13.8 + 0.2 * Math.sin(t / 3));
            if (c.equals("ATDPN")) return "A6";
            return "OK";
        }
        if (c.equals("03")) return hasDtc ? "43010133000000" : "4300";
        if (c.equals("04")) {
            hasDtc = false;
            return "44";
        }
        if (c.length() != 4 || !c.startsWith("01")) return "?";
        int pid;
        try {
            pid = Integer.parseInt(c.substring(2), 16);
        } catch (NumberFormatException e) {
            return "?";
        }
        double speed = Math.max(0, 55 + 60 * Math.sin(t / 9));
        double rpm = 850 + speed * 28 + 250 * Math.sin(t / 1.7);
        double load = Math.min(100, 20 + speed / 3 + 15 * Math.sin(t / 2.3));
        String h = "41" + c.substring(2);
        switch (pid) {
            case 0x00:
            case 0x20:
            case 0x40:
                return h + mask(pid);
            case 0x04:
            case 0x11:
                return h + b(load * 255 / 100);
            case 0x05:
                return h + b(Math.min(90, 40 + t * 2) + 40);
            case 0x06:
                return h + b(128 + 4 * Math.sin(t));
            case 0x07:
                return h + b(131);
            case 0x0B:
                return h + b(35 + load * 0.6);
            case 0x0C:
                return h + w(rpm * 4);
            case 0x0D:
                return h + b(speed);
            case 0x0E:
                return h + b((12 + 6 * Math.sin(t / 2) + 64) * 2);
            case 0x0F:
                return h + b(28 + 40);
            case 0x10:
                return h + w((2.5 + rpm * load / 9000) * 100);
            case 0x2F:
                return h + b(0.62 * 255);
            case 0x5C:
                return h + b(Math.min(95, 35 + t * 1.5) + 40);
            default:
                return "NO DATA";
        }
    }

    private static String b(double v) {
        return String.format(Locale.US, "%02X", Math.max(0, Math.min(255, (int) Math.round(v))));
    }

    private static String w(double v) {
        return String.format(Locale.US, "%04X", Math.max(0, Math.min(65535, (int) Math.round(v))));
    }

    @Override
    public int read(long timeoutMs) throws IOException {
        try {
            Integer v = rx.poll(timeoutMs, TimeUnit.MILLISECONDS);
            return v == null ? -1 : v;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }

    @Override
    public void close() {
    }

    @Override
    public String name() {
        return "демо-режим";
    }
}
