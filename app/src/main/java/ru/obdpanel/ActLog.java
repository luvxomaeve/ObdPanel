package ru.obdpanel;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Журнал действий: что нажимал человек и как приложение на это ответило.
 * <p>
 * Пишется сам, с момента запуска приложения — включать ничего не надо. Каждая строка сразу
 * сбрасывается на диск, поэтому запись не теряется, если магнитолу выключили вместе с зажиганием
 * или приложение упало. Файл один и тот же, при новом запуске он продолжается (с отметкой
 * «ЗАПУСК»), поэтому за вечер подстроек получается один файл на всё. Когда файл перерастает
 * {@link #MAX_BYTES}, начало отрезается, а конец сохраняется.
 */
public final class ActLog {
    private static final long MAX_BYTES = 768 * 1024;
    private static final int KEEP_BYTES = 384 * 1024;
    private static final int TAIL_LINES = 400;
    public static final String FILE_NAME = "obd-panel-actions.log";

    private static final ArrayDeque<String> tail = new ArrayDeque<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("dd.MM HH:mm:ss.SSS", Locale.US);
    private static File file;

    private ActLog() {
    }

    /** Вызывается первым делом при запуске: находит файл, обрезает его, если разросся, и пишет шапку. */
    public static synchronized void init(Context ctx, String header) {
        try {
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) dir = ctx.getFilesDir();
            if (dir != null && !dir.exists()) dir.mkdirs();
            file = new File(dir, FILE_NAME);
            trimIfBig();
        } catch (Throwable t) {
            file = null;
        }
        add("");
        add("===== ЗАПУСК ===== " + header);
    }

    /** Путь к файлу журнала — показываем в диалоге, чтобы файл можно было найти вручную. */
    public static synchronized String path() {
        return file != null ? file.getAbsolutePath() : "(файл недоступен)";
    }

    public static synchronized void add(String line) {
        String stamped = line.isEmpty() ? "" : FMT.format(new Date()) + "  " + line;
        tail.addLast(stamped);
        while (tail.size() > TAIL_LINES) tail.removeFirst();
        if (file == null) return;
        try (FileOutputStream os = new FileOutputStream(file, true)) {
            os.write((stamped + "\n").getBytes("UTF-8"));
            os.flush();
        } catch (Throwable ignored) {
            // журнал не должен мешать работе приложения, даже если писать некуда
        }
    }

    /** Нажатие: кнопка, пункт меню, образец стиля. */
    public static void tap(String what) {
        add("НАЖАЛ: " + what);
    }

    /** Изменение настройки — видно, что было и что стало. */
    public static void set(String name, Object was, Object now) {
        add("НАСТРОЙКА " + name + ": было " + was + " → стало " + now);
    }

    /** Что приложение сделало в ответ: применило, показало, переключило. */
    public static void act(String what) {
        add("  → " + what);
    }

    public static void state(String what) {
        add("СОСТОЯНИЕ: " + what);
    }

    public static void err(String where, Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        add("ОШИБКА в " + where + ": " + sw.toString().trim());
    }

    /** Цвет в журнале читаемым видом — как в коде, чтобы сразу сверить с настройкой. */
    public static String color(int argb) {
        return String.format(Locale.US, "#%08X", argb);
    }

    /** Последние строки — для показа на экране магнитолы, без чтения всего файла. */
    public static synchronized String tailText() {
        StringBuilder sb = new StringBuilder();
        for (String l : tail) sb.append(l).append('\n');
        return sb.toString();
    }

    /** Весь журнал из файла — для сохранения и отправки. */
    public static synchronized String readAll() {
        if (file == null || !file.exists()) return tailText();
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] buf = new byte[(int) Math.min(raf.length(), MAX_BYTES)];
            raf.seek(raf.length() - buf.length);
            raf.readFully(buf);
            return new String(buf, "UTF-8");
        } catch (Throwable t) {
            return tailText();
        }
    }

    public static synchronized void clear() {
        tail.clear();
        try {
            if (file != null) file.delete();
        } catch (Throwable ignored) {
        }
    }

    /** Падение приложения тоже попадает в журнал — видно, что было нажато прямо перед ним. */
    public static void installCrashHandler() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
            try {
                err("падение приложения (поток " + thread.getName() + ")", ex);
            } catch (Throwable ignored) {
            }
            if (prev != null) prev.uncaughtException(thread, ex);
        });
    }

    /** Если файл разросся — оставляем только конец, начало отрезаем. */
    private static void trimIfBig() {
        try {
            if (file == null || !file.exists() || file.length() <= MAX_BYTES) return;
            byte[] keep;
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                keep = new byte[KEEP_BYTES];
                raf.seek(raf.length() - KEEP_BYTES);
                raf.readFully(keep);
            }
            try (FileOutputStream os = new FileOutputStream(file, false)) {
                os.write("…начало журнала отрезано по размеру…\n".getBytes("UTF-8"));
                os.write(keep);
                os.flush();
            }
        } catch (Throwable ignored) {
        }
    }
}
