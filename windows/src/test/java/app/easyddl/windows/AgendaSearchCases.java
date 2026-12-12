package app.easyddl.windows;

import java.awt.event.InputMethodEvent;
import java.awt.font.TextHitInfo;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;

public final class AgendaSearchCases {
    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var field = new AgendaSearch();
            var queries = new ArrayList<String>();
            field.onChange(() -> queries.add(field.query()));
            input(field, "guo", 0);
            input(field, "guoke", 0);
            if (!queries.isEmpty()) throw new AssertionError("pre-edit filtered the agenda");
            input(field, "国科", 2);
            input(field, "da", 0);
            input(field, "", 0);
            if (!field.query().equals("国科") || !queries.equals(List.of("国科")))
                throw new AssertionError("commit/cancel changed position " + queries);
            field.reset();
            if (!field.getText().isEmpty() || !field.query().isEmpty() || queries.size() != 1)
                throw new AssertionError("reset rendered an intermediate filter");
            field.setText("光学");
            field.setText("");
            if (!queries.equals(List.of("国科", "光学", ""))) throw new AssertionError(queries);
        });
    }

    private static void input(AgendaSearch field, String value, int committed) {
        field.processInputMethodEvent(new InputMethodEvent(field, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                value.isEmpty() ? null : new AttributedString(value).getIterator(), committed,
                TextHitInfo.leading(value.length()-committed), null));
    }
}
