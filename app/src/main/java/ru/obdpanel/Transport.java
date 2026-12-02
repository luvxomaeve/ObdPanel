package ru.obdpanel;

import java.io.IOException;

/** Канал связи с адаптером ELM327 (Bluetooth, BLE, Wi-Fi или демо). */
public abstract class Transport {
    public abstract void open() throws Exception;

    public abstract void write(byte[] data) throws IOException;

    /** Возвращает следующий байт (0..255) или -1, если за timeoutMs ничего не пришло. */
    public abstract int read(long timeoutMs) throws IOException;

    public abstract void close();

    public abstract String name();
}
