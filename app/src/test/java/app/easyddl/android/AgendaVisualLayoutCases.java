package app.easyddl.android;

public final class AgendaVisualLayoutCases {
    public static void main(String[] args) {
        // Representative measured widths in one pixel coordinate space, not device screenshots.
        check(AgendaVisualLayout.inlineDeadline(336, 144, 94, 12));
        check(AgendaVisualLayout.inlineDeadline(250, 144, 94, 12));
        check(!AgendaVisualLayout.inlineDeadline(249, 144, 94, 12));
        check(!AgendaVisualLayout.inlineDeadline(296, 231, 135, 12));
        check(AgendaVisualLayout.inlineDeadline(530, 231, 135, 12));
        check(!AgendaVisualLayout.inlineDeadline(336, 144, 190, 12));
        check(AgendaVisualLayout.join("", "示例").equals("示例"));
        check(AgendaVisualLayout.join("待确认", "").equals("待确认"));
        check(AgendaVisualLayout.join("待确认", "示例").equals("待确认 · 示例"));
        check(AgendaVisualLayout.join("", "").isEmpty());
        // The same long title with an typical-sized deadline stamp can
        // go inline at comfortable widths; a narrow host keeps the title full-width.
        check(AgendaVisualLayout.inlineDeadline(448, 152, 101, 12));
        check(!AgendaVisualLayout.inlineDeadline(234, 152, 101, 12));
        check(!AgendaVisualLayout.emphasizeTime(false, false, false));
        check(AgendaVisualLayout.emphasizeTime(false, true, false));
        check(AgendaVisualLayout.emphasizeTime(false, false, true));
        check(!AgendaVisualLayout.emphasizeTime(true, false, true));
        System.out.println("AgendaVisualLayout: 16 assertions passed");
    }

    private static void check(boolean expected) {
        if (!expected) throw new AssertionError("Visual layout policy regression");
    }
}
