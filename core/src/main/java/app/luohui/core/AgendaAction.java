package app.luohui.core;

public sealed interface AgendaAction permits AgendaStatus, AgendaReminder, UcasLecturePortal.Request {
    Intake.Kind kind();

    default boolean matchesKind(Intake.Kind actual) { return kind() == null || kind() == actual; }
}
