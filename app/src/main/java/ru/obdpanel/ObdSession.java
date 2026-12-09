package ru.obdpanel;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Фоновый поток: подключается к машине, опрашивает датчики, сам переподключается при обрыве. */
public class ObdSession extends Thread {
    public interface Listener {
        void onStatus(String text, boolean connected);

        void onConnected(CarLink link);

        /** unitHint — подпись единиц, если она меняется на ходу (иначе null). */
        void onValue(int id, double value, String unitHint);

        void onDtc(List<String> codes, String error, String clearWarning);

        /** Ответ на requestClearWarning() — текст предупреждения для отдельной кнопки сброса. */
        void onClearWarning(String warning);

        void onCleared(boolean ok);

        /** Коды, прочитанные самим приложением: при подключении и при фоновой проверке. */
        void onFaults(List<String> codes);

        /** Ответ на requestProbeUnits(): found — список найденных адресов, null — протокол не поддерживает поиск. */
        void onProbe(List<String> found, String error);

        /** Ответ на requestScan(): что машина отдаёт по полному справочнику, или причина отказа. */
        void onScan(SsmScan scan, String error);
    }

    /** Откуда брать справочник: грузится по ROM ID уже на потоке опроса, файл большой. */
    public interface DefsLoader {
        SsmDefs.Pack load(String romId) throws Exception;
    }

    public interface Factory {
        List<CarLink> create() throws Exception;
    }

    private interface Task {
        void run(CarLink link) throws IOException;
    }

    private final Factory factory;
    private final Listener listener;
    private final ConcurrentLinkedQueue<Task> tasks = new ConcurrentLinkedQueue<>();
    private volatile boolean running = true;
    private volatile boolean connected;
    private volatile CarLink current;
    private volatile boolean autoDtc;

    private double litres, km;
    private long lastFuelTime;
    private double lastMaf = -1, lastSpeed = -1;

    public ObdSession(Factory factory, Listener listener) {
        super("obd-session");
        this.factory = factory;
        this.listener = listener;
    }

    /** Включает фоновую проверку ошибок маленькими порциями. */
    public void setAutoDtc(boolean on) {
        autoDtc = on;
    }

    public boolean isConnected() {
        return connected;
    }

    public void shutdown() {
        running = false;
        interrupt();
        final CarLink l = current;
        if (l != null) {
            new Thread(l::close).start();
        }
    }

    public void requestDtc() {
        tasks.add(link -> {
            try {
                List<String> codes = link.readDtc();
                listener.onFaults(codes);
                listener.onDtc(codes, null, link.clearWarning());
            } catch (IOException e) {
                listener.onDtc(null, e.getMessage(), null);
            }
        });
    }

    public void requestClear() {
        tasks.add(link -> listener.onCleared(link.clearDtc()));
    }

    /** Отдельная кнопка сброса, не привязанная к чтению кодов ошибок: сначала только предупреждение. */
    public void requestClearWarning() {
        tasks.add(link -> listener.onClearWarning(link.clearWarning()));
    }

    /** Поиск других блоков на шине (АБС и т.п.) — долгая задача, занимает очередь опроса на время поиска. */
    public void requestProbeUnits() {
        tasks.add(link -> {
            try {
                listener.onProbe(link.probeUnits(), null);
            } catch (IOException e) {
                listener.onProbe(null, e.getMessage());
            }
        });
    }

    /**
     * Проверка машины по полному справочнику: занимает очередь опроса на несколько секунд, поэтому
     * приборы на это время замирают — предупреждаем об этом в диалоге перед запуском.
     */
    public void requestScan(final DefsLoader loader) {
        tasks.add(link -> {
            if (!(link instanceof SsmLink)) {
                listener.onScan(null, "Полный справочник есть только для Subaru по протоколу SSM. "
                        + "Через ELM327 список параметров задаёт сам адаптер.");
                return;
            }
            SsmLink ssm = (SsmLink) link;
            try {
                SsmDefs.Pack pack = loader.load(ssm.romId());
                listener.onScan(ssm.scan(pack), null);
            } catch (IOException e) {
                listener.onScan(null, "связь оборвалась: " + e.getMessage());
            } catch (Exception e) {
                listener.onScan(null, "справочник не прочитался: " + e);
            }
        });
    }

    @Override
    public void run() {
        while (running) {
            CarLink link = null;
            try {
                listener.onStatus("Подключение к адаптеру…", false);
                Exception first = null;
                for (CarLink cand : factory.create()) {
                    if (!running) break;
                    try {
                        current = cand;
                        cand.connect();
                        link = cand;
                        break;
                    } catch (Exception e) {
                        if (first == null) first = e;
                        cand.close();
                    }
                }
                if (!running) break;
                if (link == null) {
                    throw first != null ? first : new IOException("адаптер не выбран");
                }
                connected = true;
                listener.onConnected(link);
                listener.onStatus("Подключено: " + link.name(), true);
                // один раз при подключении: есть ли сохранённые ошибки
                try {
                    listener.onFaults(link.readDtc());
                } catch (IOException e) {
                    // не прочитались — не беда, остаётся кнопка «Ошибки»
                }
                poll(link);
            } catch (Exception e) {
                if (!running) break;
                String msg = e.getMessage();
                if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
                listener.onStatus("Нет связи: " + msg + ". Повтор через 5 с…", false);
            } finally {
                connected = false;
                tasks.clear();
                if (link != null) link.close();
                current = null;
            }
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void poll(CarLink link) throws IOException {
        int cycle = 0;
        int silent = 0;
        final boolean fuelByMaf = link.has(Ids.FUEL_NOW);
        lastFuelTime = 0;
        lastMaf = -1;
        lastSpeed = -1;
        CarLink.Sink sink = (id, v) -> {
            if (id == Ids.MAF) lastMaf = v;
            if (id == Ids.SPEED) lastSpeed = v;
            listener.onValue(id, v, null);
        };
        while (running) {
            Task task;
            while ((task = tasks.poll()) != null) task.run(link);

            boolean any = link.poll(cycle % 10 == 0, sink);
            cycle++;
            if (any && autoDtc) {
                List<String> found = link.dtcStep();
                if (found != null) listener.onFaults(found);
            }
            if (any && fuelByMaf && lastMaf >= 0 && lastSpeed >= 0) fuel(lastMaf, lastSpeed);

            if (any) {
                if (silent >= 3) listener.onStatus("Подключено: " + link.name(), true);
                silent = 0;
            } else {
                silent++;
                if (silent == 3) listener.onStatus("Адаптер на связи, но ЭБУ молчит (зажигание выключено?)", true);
                if (silent > 15) throw new IOException("ЭБУ не отвечает");
                try {
                    Thread.sleep(500);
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
            listener.onValue(Ids.FUEL_NOW, Math.min(99.9, lph / speedKmh * 100.0), "л/100 км");
        } else {
            listener.onValue(Ids.FUEL_NOW, lph, "л/ч");
        }
        if (km > 0.2) listener.onValue(Ids.FUEL_AVG, litres / km * 100.0, null);
    }
}
