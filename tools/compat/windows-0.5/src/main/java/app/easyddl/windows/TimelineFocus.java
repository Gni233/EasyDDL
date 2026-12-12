package app.easyddl.windows;

import java.time.LocalDate;
import java.util.List;

/**
 * Timeline emphasis is resolved from stable item references, never from list positions. A missing
 * reference simply produces no marker so callers can leave the axis untouched instead of guessing.
 */
final class TimelineFocus {
    record Span(long ref, LocalDate day) {}

    private TimelineFocus() {}

    static LocalDate dayFor(List<Span> spans, long ref) {
        if (ref <= 0 || spans == null) return null;
        for (Span span : spans) {
            if (span != null && span.ref() == ref && span.day() != null) return span.day();
        }
        return null;
    }

    /** Higher priority ring wins when a day is both selected and nearest. */
    static int ringPriority(boolean selected, boolean nearest) {
        return selected ? 2 : nearest ? 1 : 0;
    }
}
