package ru.obdpanel;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Фоновый поток: подключается к адаптеру, опрашивает датчики, сам переподключается при обрыве. */
public class ObdSession extends Thread {
    public static final int ID_VOLTAGE = 1000;
    public static final int ID_FUEL_NOW = 1001;   // л/100 км (или л/ч на месте)
    public static final int ID_FUEL_AVG = 1002;   // средний за поездку, л/100 км

    public static final int[] FAST = {0x0C, 0x0D, 0x04, 0x11, 0x10, 0x0B, 0x0E};
    public static final int[] SLOW = {0x05, 0x0F, 0x2F, 0x5C, 0x06, 0x07};

    public interface Listener {
        void onStatus(String text, boolean connected);

        void onConnected(Elm327 elm);

        /** unitHint — подпись единиц, если она меняется на ходу (иначе null). */
        void onValue(int id, double value, String unitHint);

        void onDtc(List<String> codes, String error);

        void onCleared(boolean ok);
    }

    public interface Factory {
        List<Transport> create() throws Exception;
    }

    private interface Task {
        void run(Elm327 elm) throws IOException;
    }

    private final Factory factory;
    private final Listener listener;
    private final ConcurrentLinkedQueue<Task> tasks = new ConcurrentLinkedQueue<>();
    private volatile boolean running = true;
    private volatile boolean connected;
    private volatile Transport current;

    private double litres, km;
    private long lastFuelTime;

    public ObdSession(Factory factory, Listener listener) {
        super("obd-session");
        this.factory = factory;
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected;
    }

    public void shutdown() {
        running = false;
        interrupt();
        final Transport t = current;
        if (t != null) {
            new Thread(t::close).start();
        }
    }

    public void requestDtc() {
        tasks.add(elm -> {
            try {
                listener.onDtc(elm.readDtc(), null);
            } catch (IOException e) {
                listener.onDtc(null, e.getMessage());
                throw e;
            }
        });
    }

    public void requestClear() {
        tasks.add(elm -> listener.onCleared(elm.clearDtc()));
    }

    @Override
    public void run() {
        while (running) {
            Transport t = null;
            try {
                listener.onStatus("Подключение к адаптеру…", false);
                Exception first = null;
                for (Transport cand : factory.create()) {
                    if (!running) break;
                    try {
                        current = cand;
                        cand.open();
                        t = cand;
                        break;
                    } catch (Exception e) {
                        if (first == null) first = e;
                        cand.close();
                    }
                }
                if (!running) break;
                if (t == null) {
                    throw first != null ? first : new IOException("адаптер не выбран");
                }
                Elm327 elm = new Elm327(t);
                listener.onStatus("Адаптер найден, связь с автомобилем…", false);
                elm.init();
                connected = true;
                listener.onConnected(elm);
                listener.onStatus("Подключено: " + t.name(), true);
                poll(elm);
            } catch (Exception e) {
                if (!running) break;
                String msg = e.getMessage();
                if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
                listener.onStatus("Нет связи: " + msg + ". Повтор через 5 с…", false);
            } finally {
                connected = false;
                tasks.clear();
                if (t != null) t.close();
                current = null;
            }
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void poll(Elm327 elm) throws IOException {
        int cycle = 0;
        int silent = 0;
        boolean hasMaf = elm.isSupported(0x10);
        lastFuelTime = 0;
        while (running) {
            Task task;
            while ((task = tasks.poll()) != null) task.run(elm);

            boolean any = false;
            Double speed = null, maf = null;
            for (int pid : FAST) {
                if (!elm.isSupported(pid)) continue;
                Double v = elm.readPid(pid);
                if (v == null) continue;
                any = true;
                if (pid == 0x0D) speed = v;
                if (pid == 0x10) maf = v;
                listener.onValue(pid, v, null);
            }
            if (hasMaf && maf != null && speed != null) fuel(maf, speed);

            if (cycle % 10 == 0) {
                for (int pid : SLOW) {
                    if (!elm.isSupported(pid)) continue;
                    Double v = elm.readPid(pid);
                    if (v != null) listener.onValue(pid, v, null);
                }
                Double volt = elm.readVoltage();
                if (volt != null) listener.onValue(ID_VOLTAGE, volt, null);
            }
            cycle++;

            if (any) {
                if (silent >= 3) listener.onStatus("Подключено", true);
                silent = 0;
            } else {
                silent++;
                if (silent == 3) listener.onStatus("Адаптер на связи, но ЭБУ молчит (зажигание выключено?)", true);
                if (silent > 20) throw new IOException("ЭБУ не отвечает");
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    /** Расход по датчику массового расхода воздуха (для бензина: 14,7 кг воздуха на 1 кг топлива). */
    private void fuel(double mafGramsPerSec, double speedKmh) {
        double lph = mafGramsPerSec * 3600.0 / (14.7 * 745.0);
        long now = System.currentTimeMillis();
        if (lastFuelTime != 0) {
            double hours = (now - lastFuelTime) / 3600000.0;
            if (hours < 0.01) {
                litres += lph * hours;
                km += speedKmh * hours;
            }
        }
        lastFuelTime = now;
        if (speedKmh >= 5) {
            listener.onValue(ID_FUEL_NOW, Math.min(99.9, lph / speedKmh * 100.0), "л/100 км");
        } else {
            listener.onValue(ID_FUEL_NOW, lph, "л/ч");
        }
        if (km > 0.2) listener.onValue(ID_FUEL_AVG, litres / km * 100.0, null);
    }
}
