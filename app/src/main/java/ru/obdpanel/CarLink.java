package ru.obdpanel;

import java.io.IOException;
import java.util.List;

/** Связь с автомобилем целиком: адаптер + протокол (ELM327/OBD-II или Subaru SSM через OpenPort). */
public interface CarLink {
    interface Sink {
        void value(int id, double v);
    }

    String name();

    /** Открывает адаптер и устанавливает связь с блоком управления. */
    void connect() throws Exception;

    /** Есть ли у этой машины такой датчик (после connect). */
    boolean has(int id);

    /** Один цикл опроса; slow — заодно медленно меняющиеся величины. Возвращает false, если ЭБУ промолчал. */
    boolean poll(boolean slow, Sink sink) throws IOException;

    /** Строки вида «P0335 — описание». */
    List<String> readDtc() throws IOException;

    /**
     * Фоновая проверка ошибок маленькими порциями между обычными запросами, чтобы приборы не замирали.
     * Вызывается на каждом цикле опроса; возвращает список кодов, когда очередной обход закончен, иначе null.
     */
    List<String> dtcStep() throws IOException;

    boolean clearDtc() throws IOException;

    /** Что сказать водителю перед сбросом ошибок. */
    String clearWarning();

    /**
     * Поиск других блоков на шине (АБС, подушки и т.п.) перебором адресов — только чтение, безопасно.
     * Долгая операция (десятки секунд). Поддерживается только по SSM (Subaru); для ELM327/OBD-II — null,
     * этот протокол так не умеет (у ELM327 нет понятия «адрес блока SSM»).
     */
    List<String> probeUnits() throws IOException;

    /**
     * «Сырое» прослушивание CAN-шины durationMs миллисекунд — без диагностических запросов, просто слушаем,
     * какие ID реально ходят по шине, и сколько кадров от каждого. Нужно, чтобы вычислить адрес АБС и других
     * блоков, для которых нет документированных адресов. Поддерживается только адаптерами с CAN (OpenPort2);
     * для ELM327/OBD-II — null, этот протокол так не умеет.
     */
    List<String> sniffCan(long durationMs) throws IOException;

    void close();
}
