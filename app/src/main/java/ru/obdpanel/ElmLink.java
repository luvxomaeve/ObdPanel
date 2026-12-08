package ru.obdpanel;

import java.io.IOException;
import java.util.List;

/** Стандартный OBD-II через адаптер ELM327 (Bluetooth, BLE, Wi-Fi) или демо-режим. */
public class ElmLink implements CarLink {
    private static final int[] FAST = {Ids.RPM, Ids.SPEED, Ids.LOAD, Ids.THROTTLE, Ids.MAF, Ids.MAP, Ids.TIMING};
    private static final int[] SLOW = {Ids.COOLANT, Ids.INTAKE, Ids.FUEL_LEVEL, Ids.OIL_TEMP,
            Ids.FUEL_TRIM_SHORT, Ids.FUEL_TRIM_LONG};

    private final Transport transport;
    private Elm327 elm;

    public ElmLink(Transport transport) {
        this.transport = transport;
    }

    @Override
    public String name() {
        return transport.name();
    }

    @Override
    public void connect() throws Exception {
        transport.open();
        elm = new Elm327(transport);
        elm.init();
    }

    @Override
    public boolean has(int id) {
        if (id == Ids.VOLTAGE) return true;
        if (id == Ids.FUEL_NOW || id == Ids.FUEL_AVG) return elm != null && elm.isSupported(Ids.MAF);
        return id < 0x100 && elm != null && elm.isSupported(id);
    }

    @Override
    public boolean poll(boolean slow, Sink sink) throws IOException {
        boolean any = false;
        for (int pid : FAST) {
            if (!elm.isSupported(pid)) continue;
            Double v = elm.readPid(pid);
            if (v == null) continue;
            any = true;
            sink.value(pid, v);
        }
        if (slow) {
            for (int pid : SLOW) {
                if (!elm.isSupported(pid)) continue;
                Double v = elm.readPid(pid);
                if (v != null) sink.value(pid, v);
            }
            Double volt = elm.readVoltage();
            if (volt != null) sink.value(Ids.VOLTAGE, volt);
        }
        return any;
    }

    @Override
    public List<String> readDtc() throws IOException {
        List<String> codes = elm.readDtc();
        for (int i = 0; i < codes.size(); i++) {
            String c = codes.get(i);
            String where;
            switch (c.charAt(0)) {
                case 'P':
                    where = "двигатель / трансмиссия";
                    break;
                case 'C':
                    where = "шасси";
                    break;
                case 'B':
                    where = "кузов";
                    break;
                default:
                    where = "шина данных";
            }
            codes.set(i, c + " — " + where);
        }
        return codes;
    }

    private long lastDtcScan;

    @Override
    public List<String> dtcStep() throws IOException {
        // у OBD-II коды читаются одним коротким запросом — достаточно раз в минуту
        long now = System.currentTimeMillis();
        if (now - lastDtcScan < 60000) return null;
        lastDtcScan = now;
        return readDtc();
    }

    @Override
    public boolean clearDtc() throws IOException {
        return elm.clearDtc();
    }

    @Override
    public String clearWarning() {
        return "Коды будут стёрты из памяти ЭБУ, лампа Check Engine погаснет. "
                + "Если неисправность не устранена, ошибка появится снова. "
                + "Делайте сброс на стоящем автомобиле: зажигание включено, двигатель заглушён.";
    }

    @Override
    public java.util.List<String> probeUnits() {
        return null; // у ELM327/OBD-II нет понятия адреса блока SSM — поиск блоков тут не выполним
    }

    @Override
    public java.util.List<String> sniffCan(long durationMs) {
        return null; // ELM327/OBD-II тут не умеет — нет доступа к сырым CAN-кадрам этим адаптером
    }

    @Override
    public void close() {
        transport.close();
    }
}
