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
 * или приложение упало.
 * <p>
 * <b>Один файл на одну прошивку.</b> Имя файла содержит версию: {@code obd-panel-1.72.log}. Внутри
 * одной версии журнал продолжается между запусками (с отметкой «ЗАПУСК»), поэтому за вечер
 * подстроек выходит один файл. Новая сборка — новый файл, и старые записи с ним не смешиваются:
 * на разбор всегда нужен файл с номером той версии, которая стоит на магнитоле. Когда файл
 * перерастает {@link #MAX_BYTES}, начало отрезается, а конец сохраняется.
 */
public final class ActLog {
    private static final long MAX_BYTES = 768 * 1024;
    private static final int KEEP_BYTES = 384 * 1024;
    private static final int TAIL_LINES = 400;
    /** Сколько журналов прошлых версий держать во внутренней памяти, кроме текущего. */
    private static final int KEEP_OLD_FILES = 2;
    public static final String FILE_PREFIX = "obd-panel-";
    public static final String FILE_SUFFIX = ".log";

    /** Имя файла текущей прошивки, например {@code obd-panel-1.72.log}. */
    private static String fileName = FILE_PREFIX + "actions" + FILE_SUFFIX;

    private static final ArrayDeque<String> tail = new ArrayDeque<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("dd.MM HH:mm:ss.SSS", Locale.US);
    private static File file;

    private ActLog() {
    }

    /**
     * Вызывается первым делом при запуске: заводит файл этой версии, обрезает его, если разросся,
     * убирает лишние журналы прошлых версий и пишет шапку.
     */
    public static synchronized void init(Context ctx, String version, String header) {
        try {
            fileName = FILE_PREFIX + version + FILE_SUFFIX;
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) dir = ctx.getFilesDir();
            if (dir != null && !dir.exists()) dir.mkdirs();
            file = new File(dir, fileName);
            dropOldFiles(dir);
            trimIfBig();
        } catch (Throwable t) {
            file = null;
        }
        add("");
        add("===== ЗАПУСК ===== " + header);
    }

    /** Имя файла журнала этой прошивки — его и надо забрать с флешки на разбор. */
    public static synchronized String fileName() {
        return fileName;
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

    /**
     * Внутри приложения держим журнал текущей версии и пару прошлых — на случай, если копию с
     * флешки ещё не забрали. Всё, что старше, удаляем: место на магнитоле не бесконечное, а старые
     * записи только мешают искать нужное.
     */
    private static void dropOldFiles(File dir) {
        try {
            File[] all = dir.listFiles();
            if (all == null) return;
            java.util.List<File> old = new java.util.ArrayList<>();
            for (File f : all) {
                String n = f.getName();
                if (n.equals(fileName)) continue;
                if (n.equals(FILE_PREFIX + "actions" + FILE_SUFFIX)) {
                    // имя до версии 1.72: журнал всех прошивок вперемешку, он и был проблемой
                    f.delete();
                    continue;
                }
                if (n.startsWith(FILE_PREFIX) && n.endsWith(FILE_SUFFIX)) old.add(f);
            }
            if (old.size() <= KEEP_OLD_FILES) return;
            java.util.Collections.sort(old, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (int i = KEEP_OLD_FILES; i < old.size(); i++) old.get(i).delete();
        } catch (Throwable ignored) {
        }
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
