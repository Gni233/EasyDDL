package app.luohui.core;

public final class PaperColors {
    public record Palette(int paper, int surface, int rail, int panel, int selected, int edge, int axis, int past,
                          int pastText, int ink, int muted, int accent, int accentText, int onAccent,
                          int ochre, int green, int teal, int mauve, int urgent, int future, int completed,
                          int urgentMark, int futureMark, int completedMark, int undatedMark) {
        public int deadline(Timeline.DeadlineStatus status) {
            return switch (status) {
                case PAST -> pastText;
                case URGENT -> urgent;
                case FUTURE -> future;
                case COMPLETED -> completed;
                case UNDATED -> accentText;
            };
        }

        public int deadlineMark(Timeline.DeadlineStatus status) {
            return switch (status) {
                case PAST -> past;
                case URGENT -> urgentMark;
                case FUTURE -> futureMark;
                case COMPLETED -> completedMark;
                case UNDATED -> undatedMark;
            };
        }
    }

    public static final Palette LIGHT = new Palette(
            0xfff5f7fa, 0xffffffff, 0xffedf1f7, 0xffe6ebf4, 0xffe6eeff, 0xffd3dbe7, 0xff8592a6, 0xff9aa3b2,
            0xff616c7b, 0xff172033, 0xff526074, 0xff3154c2, 0xff1e4fd3, 0xffffffff,
            0xff86580f, 0xff1f6949, 0xff216879, 0xff6f4e94, 0xffc51943, 0xff8a5700, 0xff00794c,
            0xffec3658, 0xffffb51f, 0xff13aa71, 0xff3f6df4);

    public static final Palette DARK = new Palette(
            0xff111722, 0xff1a2230, 0xff202a3a, 0xff283448, 0xff273957, 0xff3e4b61, 0xff6e7d96, 0xff69778d,
            0xffa6b0c0, 0xfff1f4fa, 0xffb3bed0, 0xff8faaff, 0xffaac4ff, 0xff14203a,
            0xfff2c75c, 0xff79d6a2, 0xff81cddc, 0xffd0adee, 0xffff798c, 0xffffd15b, 0xff64e4a7,
            0xffff5875, 0xffffc343, 0xff3ee298, 0xff70a5fe);

    public static final int PAPER = 0xfff6f2ea;
    public static final int SURFACE = 0xfffcfaf5;
    public static final int RAIL = 0xffefeae0;
    public static final int PANEL = 0xffe8e0d3;
    public static final int SELECTED = 0xffeee0d6;
    public static final int EDGE = 0xffddd5c8;
    public static final int AXIS = 0xffa39787;
    public static final int PAST = 0xff89847c;
    public static final int PAST_TEXT = 0xff686258;
    public static final int INK = 0xff292620;
    public static final int MUTED = 0xff71675b;
    public static final int ACCENT = 0xff8c4434;
    public static final int ACCENT_DARK = 0xff763629;
    public static final int OCHRE = 0xff8a5f26;
    public static final int GREEN = 0xff386949;
    public static final int TEAL = 0xff3c6658;
    public static final int MAUVE = 0xff795669;

    private PaperColors() {}
}
