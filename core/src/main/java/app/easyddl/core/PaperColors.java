package app.easyddl.core;

public final class PaperColors {
    public record Palette(int paper, int surface, int rail, int panel, int selected, int edge, int axis, int past,
                          int pastText, int ink, int body, int muted, int accent, int accentText, int onAccent,
                          int ochre, int green, int teal, int mauve, int urgentSurface, int urgentText,
                          int urgentMark, int futureMark, int futureOutline, int completedMark, int undatedMark) {
        public int deadlineMark(Timeline.DeadlineStatus status) {
            return switch (status) {
                case PAST -> past;
                case URGENT -> urgentMark;
                case FUTURE -> futureMark;
                case COMPLETED -> completedMark;
                case UNDATED -> undatedMark;
            };
        }

        public int deadlineMarkOutline(Timeline.DeadlineStatus status) {
            return status == Timeline.DeadlineStatus.FUTURE ? futureOutline : 0;
        }
    }

    public static final Palette LIGHT = new Palette(
            0xfff7f7f7, 0xffffffff, 0xfff1f1f1, 0xffededed, 0xffeaeaea, 0xffdedede, 0xff858585, 0xffa3a3a3,
            0xff626262, 0xff181818, 0xff383838, 0xff626262, 0xff222222, 0xff1e4fd3, 0xffffffff,
            0xff86580f, 0xff1f6949, 0xff216879, 0xff6f4e94, 0xfffbedea, 0xffae2925,
            0xffdf3c36, 0xffffda24, 0xff806500, 0xff13aa71, 0xff3f6df4);

    public static final Palette DARK = new Palette(
            0xff111111, 0xff1c1c1c, 0xff242424, 0xff2b2b2b, 0xff333333, 0xff3d3d3d, 0xff757575, 0xff707070,
            0xffaaaaaa, 0xfff2f2f2, 0xffcccccc, 0xffa3a3a3, 0xffededed, 0xffaac4ff, 0xff171717,
            0xfff2c75c, 0xff79d6a2, 0xff81cddc, 0xffd0adee, 0xff392523, 0xffffaaa4,
            0xffff6b62, 0xffffda24, 0, 0xff3ee298, 0xff70a5fe);

    public static final Palette LIME = new Palette(
            0xfff7f8ef, 0xfffffffa, 0xffeff2de, 0xffe8edcf, 0xffe3e9c7, 0xffd6ddb5, 0xff778151, 0xff9a9f8e,
            0xff5e6254, 0xff242c16, 0xff424b2d, 0xff5a633f, 0xff3e5523, 0xff213e0c, 0xfffcfff5,
            LIGHT.ochre(), LIGHT.green(), LIGHT.teal(), LIGHT.mauve(), LIGHT.urgentSurface(), LIGHT.urgentText(),
            LIGHT.urgentMark(), LIGHT.futureMark(), LIGHT.futureOutline(), LIGHT.completedMark(), LIGHT.undatedMark());

    private PaperColors() {}
}
