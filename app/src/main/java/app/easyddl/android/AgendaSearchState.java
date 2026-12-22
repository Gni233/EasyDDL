package app.easyddl.android;

/** Home search text and presentation survive replacing the agenda view. */
record AgendaSearchState(String text, boolean expanded) {
    private static final AgendaSearchState CLOSED = new AgendaSearchState("", false);

    AgendaSearchState {
        if (text == null) text = "";
        // Older saved state only kept the query. A meaningful query must remain visible.
        expanded = expanded || hasQuery(text);
    }

    // String.isBlank is not present on every Android release we support.
    private static boolean hasQuery(String text) {
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            if (!Character.isWhitespace(codePoint)) return true;
            offset += Character.charCount(codePoint);
        }
        return false;
    }

    static AgendaSearchState closed() {
        return CLOSED;
    }

    AgendaSearchState open() {
        return new AgendaSearchState(text, true);
    }

    AgendaSearchState clearQuery() {
        return new AgendaSearchState("", expanded);
    }

    AgendaSearchState edit(String value) {
        return new AgendaSearchState(value, true);
    }
}
