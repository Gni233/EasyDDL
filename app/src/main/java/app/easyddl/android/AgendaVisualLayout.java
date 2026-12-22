package app.easyddl.android;

/** Size decision shared by the agenda rows; the caller measures with Android's actual scaled text. */
final class AgendaVisualLayout {
    private AgendaVisualLayout() {}

    static boolean inlineDeadline(int available, int titleReserve, int stamp, int gap) {
        return fitsTogether(available, titleReserve, stamp, gap);
    }

    static boolean fitsTogether(int available, int first, int second, int gap) {
        return available >= first + second + gap;
    }

    static boolean emphasizeTime(boolean historical, boolean urgent, boolean overdue) {
        return !historical && (urgent || overdue);
    }

    static String join(String main, String detail) {
        if (main.isEmpty()) return detail;
        return detail.isEmpty() ? main : main + " · " + detail;
    }
}
