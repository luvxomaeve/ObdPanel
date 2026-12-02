package ru.obdpanel;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;

/** Общая часть для каналов на потоках (Bluetooth SPP и Wi-Fi). */
public abstract class StreamTransport extends Transport {
    protected InputStream in;
    protected OutputStream out;

    @Override
    public void write(byte[] data) throws IOException {
        if (out == null) throw new IOException("Соединение закрыто");
        out.write(data);
        out.flush();
    }

    @Override
    public int read(long timeoutMs) throws IOException {
        if (in == null) throw new IOException("Соединение закрыто");
        long end = System.currentTimeMillis() + timeoutMs;
        while (true) {
            if (in.available() > 0) return in.read() & 0xFF;
            if (System.currentTimeMillis() >= end) return -1;
            try {
                Thread.sleep(4);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
        }
    }
}
