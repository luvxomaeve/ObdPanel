package ru.obdpanel;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

/**
 * Свой генератор сигналов вместо встроенного ToneGenerator.
 * <p>
 * Причина отказаться от ToneGenerator: его каталог — это десяток телефонных тонов с жёстко
 * заданными частотами и длительностями, все мягкие и в машине неслышные. Нужного «рваного»
 * сигнала там нет и быть не может. Здесь сигнал считается в PCM, поэтому частота, тембр, ритм
 * и перегруз — свободные параметры.
 * <p>
 * Играем через AudioTrack с назначением USAGE_ALARM: на магнитоле у будильника своя громкость,
 * не связанная с музыкой. Раньше сигнал шёл на канал музыки и при тихой музыке был не слышен.
 */
public final class Beeper {

    private static final int RATE = 44100;

    // ---------- описание сигнала ----------

    /** Отрезок: тишина (частот нет), ровный тон или скольжение от первой частоты к sweepTo. */
    public static final class Seg {
        final int ms;
        final double[] freq;
        final double[] weight;
        /** Куда едет каждая частота; NaN — стоит на месте. Своя цель у каждой нужна, чтобы
         *  расстроенная пара скользила вместе и дрожь от биения сохранялась на всём вое. */
        final double[] to;

        private Seg(int ms, double[] freq, double[] weight, double[] to) {
            this.ms = ms;
            this.freq = freq;
            this.weight = weight;
            this.to = to;
        }

        /** Тишина. */
        static Seg gap(int ms) {
            return new Seg(ms, new double[0], new double[0], new double[0]);
        }

        /** Ровный тон из нескольких частот со своими весами. Веса нужны, чтобы сумма не хрипела. */
        static Seg tone(int ms, double[] freq, double[] weight) {
            double[] to = new double[freq.length];
            for (int i = 0; i < to.length; i++) to[i] = Double.NaN;
            return new Seg(ms, freq, weight, to);
        }

        /** Скольжение одной частоты. */
        static Seg sweep(int ms, double from, double at) {
            return new Seg(ms, new double[]{from}, new double[]{1}, new double[]{at});
        }

        /** Скольжение расстроенной пары: обе частоты едут, расстройка сохраняется. */
        static Seg sweepRough(int ms, double from, double at, double detune) {
            return new Seg(ms, new double[]{from, from + detune}, new double[]{0.56, 0.56},
                    new double[]{at, at + detune});
        }
    }

    public static final int WAVE_SQUARE = 0, WAVE_SAW = 1, WAVE_SINE = 2;

    /** Готовый сигнал: имя для меню, ритм, тембр, усиление и нужен ли перегруз. */
    public static final class Voice {
        public final String id, name, about;
        final Seg[] cycle;
        final int cycles, wave;
        final double gain;
        final boolean clip;

        Voice(String id, String name, String about, int wave, double gain, boolean clip,
              int cycles, Seg[] cycle) {
            this.id = id;
            this.name = name;
            this.about = about;
            this.wave = wave;
            this.gain = gain;
            this.clip = clip;
            this.cycles = cycles;
            this.cycle = cycle;
        }

        int cycleMs() {
            int n = 0;
            for (Seg s : cycle) n += s.ms;
            return n;
        }
    }

    // ---------- сборка ритмов ----------

    /** Дробь «дятла»: n импульсов, затем передышка. */
    private static Seg[] drum(int n, int onMs, int offMs, int tailMs, double[] f, double[] w) {
        Seg[] out = new Seg[n * 2];
        for (int i = 0; i < n; i++) {
            out[i * 2] = Seg.tone(onMs, f, w);
            out[i * 2 + 1] = Seg.gap(i == n - 1 ? tailMs : offMs);
        }
        return out;
    }

    /** Вой: вверх и вниз, затем передышка. */
    private static Seg[] wail(int halfMs, double lo, double hi, int tailMs) {
        return tailMs > 0
                ? new Seg[]{Seg.sweep(halfMs, lo, hi), Seg.sweep(halfMs, hi, lo), Seg.gap(tailMs)}
                : new Seg[]{Seg.sweep(halfMs, lo, hi), Seg.sweep(halfMs, hi, lo)};
    }

    /** Вой расстроенной парой — тот же приём, что в выбранном предупреждении. */
    private static Seg[] wailRough(int halfMs, double lo, double hi, double detune, int tailMs) {
        return new Seg[]{Seg.sweepRough(halfMs, lo, hi, detune),
                Seg.sweepRough(halfMs, hi, lo, detune), Seg.gap(tailMs)};
    }

    /** Вой, рубленый на импульсы: высота едет, но звук прерывистый. */
    private static Seg[] wailChopped(int n, int onMs, int offMs, double lo, double hi,
                                     double detune, int tailMs) {
        Seg[] out = new Seg[n * 2];
        double step = (hi - lo) / n;
        for (int i = 0; i < n; i++) {
            double a = lo + step * i, b = lo + step * (i + 1);
            out[i * 2] = Seg.sweepRough(onMs, a, b, detune);
            out[i * 2 + 1] = Seg.gap(i == n - 1 ? tailMs : offMs);
        }
        return out;
    }

    private static final double[] ROUGH = {2790, 2815};
    private static final double[] ROUGH_W = {0.56, 0.56};

    // ---------- сигналы предупреждения ----------

    public static final Voice[] WARN = {
            new Voice("rough_hard", "Рваный с перегрузом",
                    "2790 + 2815 Гц через перегруз, дробь 55 через 25. Дрожь от биения плюс рычание — самый громкий.",
                    WAVE_SQUARE, 1.8, true, 7, drum(8, 55, 25, 145, ROUGH, ROUGH_W)),
            new Voice("rough", "Рваный",
                    "2790 + 2815 Гц, дробь 40 через 40. Чистая дрожь от биения, без перегруза.",
                    WAVE_SQUARE, 1.3, false, 7, drum(8, 40, 40, 160, ROUGH, ROUGH_W)),
            new Voice("rough_body", "Рваный с телом",
                    "Та же пара плюс такая же октавой ниже. Дрожь остаётся, под ней появляется основание.",
                    WAVE_SQUARE, 1.35, false, 7,
                    drum(8, 55, 25, 145, new double[]{2790, 2815, 1395, 1407},
                            new double[]{0.42, 0.42, 0.26, 0.26})),
            new Voice("woodpecker", "Дятел",
                    "Один тон 2800 Гц, дробь 40 через 40. Без дрожи, самый чистый.",
                    WAVE_SQUARE, 1.2, false, 7,
                    drum(8, 40, 40, 160, new double[]{2800}, new double[]{1})),
            new Voice("alarm_clock", "Будильник",
                    "2000 Гц, пять импульсов по 60 мс. Классический электронный будильник.",
                    WAVE_SQUARE, 1.2, false, 6,
                    drum(5, 60, 60, 260, new double[]{2000}, new double[]{1})),
            new Voice("pi3pi2", "Пи-пи-пи, пи-пи",
                    "2500 Гц: три коротких, передышка, два коротких. Неровный ритм, цепляет сразу.",
                    WAVE_SQUARE, 1.2, false, 6, new Seg[]{
                    Seg.tone(60, new double[]{2500}, new double[]{1}), Seg.gap(60),
                    Seg.tone(60, new double[]{2500}, new double[]{1}), Seg.gap(60),
                    Seg.tone(60, new double[]{2500}, new double[]{1}), Seg.gap(120),
                    Seg.tone(60, new double[]{2500}, new double[]{1}), Seg.gap(60),
                    Seg.tone(60, new double[]{2500}, new double[]{1}), Seg.gap(140)}),
            new Voice("detector", "Детектор дыма",
                    "3100 Гц, три импульса по 100 мс. Очень высокий и злой.",
                    WAVE_SQUARE, 1.25, false, 6,
                    drum(3, 100, 100, 200, new double[]{3100}, new double[]{1})),
    };

    // ---------- сигналы неисправности ----------

    /**
     * Сигналы неисправности. Первые четыре сделаны тем же приёмом, что и выбранное
     * предупреждение: расстроенная пара плюс перегруз. Отличаются от предупреждения тем, что
     * высота едет — спутать на слух невозможно, а характер остаётся знакомый.
     */
    public static final Voice[] FAULT = {
            new Voice("siren_rough", "Сирена рваная",
                    "1700 ↔ 3200 Гц расстроенной парой, с перегрузом. Дрожь как у предупреждения, но с воем.",
                    WAVE_SAW, 1.8, true, 6, wailRough(330, 1700, 3200, 25, 140)),
            new Voice("siren_rough_hi", "Сирена рваная высокая",
                    "2400 ↔ 3900 Гц расстроенной парой, с перегрузом. То же, но выше и злее.",
                    WAVE_SAW, 1.7, true, 6, wailRough(300, 2400, 3900, 25, 160)),
            new Voice("siren_chop", "Вой с дробью",
                    "Высота едет 1800 → 3200 Гц, но звук рубленый: шесть импульсов. Дробь предупреждения плюс подъём сирены.",
                    WAVE_SAW, 1.8, true, 6, wailChopped(6, 90, 40, 1800, 3200, 25, 180)),
            new Voice("raid_rough", "Воздушная тревога рваная",
                    "700 → 2600 Гц только вверх, расстроенной парой, с перегрузом. Нарастающий вой оповещения.",
                    WAVE_SAW, 1.8, true, 6,
                    new Seg[]{Seg.sweepRough(620, 700, 2600, 22), Seg.gap(180)}),
            new Voice("siren_hard", "Сирена с перегрузом",
                    "1700 ↔ 3200 Гц, с перегрузом, без расстройки. Громко и грубо, но ровнее.",
                    WAVE_SAW, 1.8, true, 6, wail(330, 1700, 3200, 140)),
            new Voice("siren", "Сирена обычная",
                    "1800 ↔ 3000 Гц, без перегруза. Спокойный вой.",
                    WAVE_SAW, 1.1, false, 6, wail(320, 1800, 3000, 160)),
            new Voice("siren_low", "Сирена пожарная",
                    "900 ↔ 1800 Гц, медленно. Густой низкий вой.",
                    WAVE_SAW, 1.2, false, 6, wail(400, 900, 1800, 0)),
            new Voice("siren_yelp", "Сирена частая",
                    "1800 ↔ 3000 Гц вдвое быстрее, два захода за цикл. Полицейский «йелп».",
                    WAVE_SAW, 1.2, false, 6, new Seg[]{
                    Seg.sweep(150, 1800, 3000), Seg.sweep(150, 3000, 1800),
                    Seg.sweep(150, 1800, 3000), Seg.sweep(150, 3000, 1800), Seg.gap(120)}),
            new Voice("siren_two", "Двухтонная с перегрузом",
                    "1550 / 2300 Гц поочерёдно, расстроенной парой, с перегрузом. Без скольжения — разборчивее воя.",
                    WAVE_SQUARE, 1.7, true, 6, new Seg[]{
                    Seg.tone(170, new double[]{1550, 1575}, new double[]{0.56, 0.56}),
                    Seg.tone(170, new double[]{2300, 2325}, new double[]{0.56, 0.56}),
                    Seg.tone(170, new double[]{1550, 1575}, new double[]{0.56, 0.56}),
                    Seg.tone(170, new double[]{2300, 2325}, new double[]{0.56, 0.56}), Seg.gap(120)}),
    };

    public static Voice warn(String id) {
        return find(WARN, id);
    }

    public static Voice fault(String id) {
        return find(FAULT, id);
    }

    private static Voice find(Voice[] list, String id) {
        if (id != null) for (Voice v : list) if (v.id.equals(id)) return v;
        return list[0];
    }

    // ---------- расчёт звука ----------

    /** Один период выбранной формы волны. Прямоугольник и пила громче синуса при том же размахе. */
    private static double shape(int wave, double phase) {
        double x = phase - Math.floor(phase);
        switch (wave) {
            case WAVE_SQUARE:
                return x < 0.5 ? 1 : -1;
            case WAVE_SAW:
                return 2 * x - 1;
            default:
                return Math.sin(2 * Math.PI * x);
        }
    }

    /**
     * Считает весь сигнал в PCM. Внутри каждого отрезка края сглаживаются за 3 мс — без этого
     * на стыках слышны щелчки. Перегруз — tanh: верхушки волны обрезаются, средняя мощность
     * растёт, а размах остаётся прежним, поэтому на слух громче без хрипа.
     */
    private static short[] render(Voice v) {
        int total = 0;
        for (int c = 0; c < v.cycles; c++) total += v.cycleMs();
        short[] pcm = new short[(int) ((long) total * RATE / 1000)];

        int at = 0;
        // фаза у каждой частоты своя и не обнуляется между отрезками: иначе на стыках щелчки
        double[] phase = new double[8];
        for (int c = 0; c < v.cycles; c++) {
            for (Seg s : v.cycle) {
                int n = (int) ((long) s.ms * RATE / 1000);
                if (s.freq.length == 0) {
                    at += n;
                    continue;
                }
                int ramp = Math.min(n / 2, RATE * 3 / 1000);
                for (int i = 0; i < n && at + i < pcm.length; i++) {
                    double sum = 0;
                    for (int k = 0; k < s.freq.length; k++) {
                        double f = s.freq[k];
                        if (!Double.isNaN(s.to[k])) f += (s.to[k] - f) * i / (double) n;
                        phase[k] += f / RATE;
                        sum += shape(v.wave, phase[k]) * s.weight[k];
                    }
                    double env = 1;
                    if (i < ramp) env = i / (double) ramp;
                    else if (i > n - ramp) env = (n - i) / (double) ramp;
                    double x = sum * v.gain * env;
                    if (v.clip) x = Math.tanh(x * 5) * 0.7;
                    if (x > 1) x = 1;
                    else if (x < -1) x = -1;
                    pcm[at + i] = (short) (x * 32000);
                }
                at += n;
            }
        }
        return pcm;
    }

    // ---------- проигрывание ----------

    private AudioTrack track;

    /** Громкость в процентах — та же шкала, что у ползунка каждого параметра. */
    public synchronized void play(Voice v, int volumePercent) {
        stop();
        try {
            short[] pcm = render(v);
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(pcm.length * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            t.write(pcm, 0, pcm.length);
            float g = Math.max(1, Math.min(100, volumePercent)) / 100f;
            t.setVolume(g * g);   // на слух ровнее прямой доли
            t.play();
            track = t;
        } catch (Exception e) {
            // на некоторых магнитолах канал будильника занят — предупреждение на экране останется
            track = null;
            ActLog.err("звуковой сигнал", e);
        }
    }

    /** Глушит сигнал сразу — по тапу на сработавший прибор. */
    public synchronized void stop() {
        AudioTrack t = track;
        track = null;
        if (t == null) return;
        try {
            t.pause();
            t.flush();
            t.stop();
        } catch (Exception ignored) {
            // уже остановлен
        }
        try {
            t.release();
        } catch (Exception ignored) {
            // уже освобождён
        }
    }

    /** Сколько примерно звучит сигнал целиком, мс — для записи в журнал. */
    public static int lengthMs(Voice v) {
        return v.cycleMs() * v.cycles;
    }
}
