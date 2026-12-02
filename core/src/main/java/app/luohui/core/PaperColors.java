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

        public int deadlineBackground(Timeline.DeadlineStatus status) {
            return this == LIGHT && status == Timeline.DeadlineStatus.FUTURE ? 0xff272727 : 0;
        }

        public int urgentSurface() { return this == LIGHT ? 0xfffaeae8 : 0xff382427; }
        public int urgentText() { return this == LIGHT ? 0xffa62a29 : 0xffffa2a5; }
    }

    public static final Palette LIGHT = new Palette(
            0xfff7f7f7, 0xffffffff, 0xfff0f0f0, 0xffe8e8e8, 0xffececec, 0xffd9d9d9, 0xff858585, 0xffa3a3a3,
            0xff626262, 0xff181818, 0xff565656, 0xff222222, 0xff1e4fd3, 0xffffffff,
            0xff86580f, 0xff1f6949, 0xff216879, 0xff6f4e94, 0xffc51943, 0xffffda24, 0xff00794c,
            0xffec3658, 0xffffda24, 0xff13aa71, 0xff3f6df4);

    public static final Palette DARK = new Palette(
            0xff111111, 0xff1c1c1c, 0xff242424, 0xff2b2b2b, 0xff333333, 0xff424242, 0xff757575, 0xff707070,
            0xffaaaaaa, 0xfff2f2f2, 0xffb3b3b3, 0xffededed, 0xffaac4ff, 0xff171717,
            0xfff2c75c, 0xff79d6a2, 0xff81cddc, 0xffd0adee, 0xffff798c, 0xffffda24, 0xff64e4a7,
            0xffff5875, 0xffffda24, 0xff3ee298, 0xff70a5fe);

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
