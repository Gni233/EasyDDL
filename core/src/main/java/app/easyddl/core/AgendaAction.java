package app.easyddl.core;

public sealed interface AgendaAction permits AgendaStatus, AgendaReminder, UcasLecturePortal.Request, InterfaceStyle.Change {
    Intake.Kind kind();

    default boolean matchesKind(Intake.Kind actual) { return kind() == null || kind() == actual; }
}
