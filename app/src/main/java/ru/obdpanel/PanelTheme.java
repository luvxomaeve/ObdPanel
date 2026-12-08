package ru.obdpanel;

/**
 * Тема оформления панели: фон экрана, плитки и верхняя строка кнопок.
 *
 * Три круглых прибора тема НЕ трогает — у них свой стиль шкалы и свой цвет подсветки. Меняется
 * только то, что вокруг: подложка под приборами, нижние плитки, вставки между приборами и кнопки.
 *
 * Объём набран тонами, а не тенями: на тёмном экране тень почти не видна, а ступенька по светлоте
 * видна всегда. Поэтому у плитки три части — светлая кромка сверху, собственное лицо с градиентом
 * и тёмная опора снизу.
 */
public final class PanelTheme {

    public static final int LAYER_NONE = 0, LAYER_CARBON = 1, LAYER_BRUSHED = 2, LAYER_PERF = 3;

    public final String name;
    /** Радиальный фон экрана: центр, середина, край. */
    public final int bgInner, bgMid, bgOuter;
    /** Фаска плитки: светлая кромка сверху, боковая рамка, тёмная опора снизу. */
    public final int tileEdge, tileRim, tileFoot;
    /** Лицо плитки сверху вниз. */
    public final int faceTop, faceMid, faceBottom;
    /** Текст в плитке: название, значение, единица. */
    public final int label, value, unit;
    /** Кнопки верхней строки: заливка, рамка, текст. */
    public final int btnFill, btnStroke, btnText;
    /** Декоративный слой поверх фона, который идёт с темой. */
    public final int layer;
    /** Светлая тема: у неё другие кромки и тени. */
    public final boolean light;

    private PanelTheme(String name, int bgInner, int bgMid, int bgOuter,
                       int tileEdge, int tileRim, int tileFoot,
                       int faceTop, int faceMid, int faceBottom,
                       int label, int value, int unit,
                       int btnFill, int btnStroke, int btnText, int layer, boolean light) {
        this.name = name;
        this.bgInner = bgInner;
        this.bgMid = bgMid;
        this.bgOuter = bgOuter;
        this.tileEdge = tileEdge;
        this.tileRim = tileRim;
        this.tileFoot = tileFoot;
        this.faceTop = faceTop;
        this.faceMid = faceMid;
        this.faceBottom = faceBottom;
        this.label = label;
        this.value = value;
        this.unit = unit;
        this.btnFill = btnFill;
        this.btnStroke = btnStroke;
        this.btnText = btnText;
        this.layer = layer;
        this.light = light;
    }

    /** Первая тема повторяет прежний вид программы, чтобы обновление ничего не сломало. */
    public static final PanelTheme[] ALL = {
            new PanelTheme("Графит",
                    0xFF0F1215, 0xFF040506, 0xFF000000,
                    0xFF85919E, 0xFF1F242A, 0xFF020202,
                    0xFF161A1E, 0xFF0C0E10, 0xFF040506,
                    0xFFB0B8C0, 0xFFFFFFFF, 0xFF95A0AB,
                    0xFF0A0C0E, 0xFF1B2025, 0xFFEBEDEF, LAYER_NONE, false),

            new PanelTheme("Карбон",
                    0xFF101112, 0xFF050505, 0xFF000000,
                    0xFF888C92, 0xFF202225, 0xFF020202,
                    0xFF17181A, 0xFF0C0D0E, 0xFF050505,
                    0xFFB2B5B8, 0xFFFFFFFF, 0xFF989CA1,
                    0xFF0A0B0C, 0xFF1C1E20, 0xFFECECED, LAYER_CARBON, false),

            new PanelTheme("Полночь",
                    0xFF081222, 0xFF02050A, 0xFF000000,
                    0xFF6491D6, 0xFF102444, 0xFF010204,
                    0xFF0B1A30, 0xFF060E1A, 0xFF02050A,
                    0xFF9BB8E5, 0xFFFFFFFF, 0xFF79A0DC,
                    0xFF050C16, 0xFF0E203C, 0xFFE6EDF8, LAYER_NONE, false),

            new PanelTheme("Янтарь",
                    0xFF221705, 0xFF0A0702, 0xFF000000,
                    0xFFD6A558, 0xFF442E0A, 0xFF040301,
                    0xFF302007, 0xFF1A1104, 0xFF0A0702,
                    0xFFE5C593, 0xFFFFFFFF, 0xFFDCB26F,
                    0xFF160F03, 0xFF3C2809, 0xFFF8F0E4, LAYER_BRUSHED, false),

            new PanelTheme("Изумруд",
                    0xFF041B14, 0xFF010806, 0xFF000000,
                    0xFF54B998, 0xFF083627, 0xFF000302,
                    0xFF06261C, 0xFF03150F, 0xFF010806,
                    0xFF90D1BC, 0xFFFFFFFF, 0xFF6BC2A6,
                    0xFF03120D, 0xFF073023, 0xFFE3F4EE, LAYER_NONE, false),

            new PanelTheme("Платина",
                    0xFFEAEDF0, 0xFFD6DCE1, 0xFFC6CDD5,
                    0xFFFFFFFF, 0xFF858C93, 0xFF64696E,
                    0xFFFFFFFF, 0xFFF0F2F4, 0xFFDFE3E8,
                    0xFF464A4E, 0xFF161718, 0xFF595D62,
                    0xFFF5F6F8, 0xFF82888F, 0xFF1A1B1D, LAYER_PERF, true),
    };

    public static PanelTheme get(int i) {
        return ALL[Math.max(0, Math.min(ALL.length - 1, i))];
    }

    public static String[] names() {
        String[] out = new String[ALL.length];
        for (int i = 0; i < ALL.length; i++) out[i] = ALL[i].name;
        return out;
    }
}
