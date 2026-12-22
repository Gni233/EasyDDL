package app.easyddl.android;

/** Standalone JVM regression cases; no Android SDK or third-party framework is needed. */
public final class AgendaSearchStateCases {
    public static void main(String[] args) {
        var closed = AgendaSearchState.closed();
        require(!closed.expanded() && closed.text().isEmpty(), "initial state is closed");
        var open = closed.open();
        require(open.expanded() && open.text().isEmpty(), "empty search can be open");
        var restored = new AgendaSearchState(open.text(), open.expanded());
        require(restored.equals(open), "replacing a view preserves its open empty search");
        var typed = restored.edit("作业");
        require(typed.expanded() && typed.text().equals("作业"), "text is kept without trimming");
        require(typed.edit("").expanded(), "deleting the last character doesn't close the field");
        require(new AgendaSearchState("旧查询", false).expanded(), "query-only old state opens search");
        require(!new AgendaSearchState("  ", false).expanded(), "old blank query stays closed");
        require(new AgendaSearchState(null, true).equals(open), "missing query may still restore open");
        require(!AgendaSearchState.closed().equals(open), "explicit close resets presentation");
        require(!new AgendaSearchState("\u2003\t", false).expanded(), "Unicode whitespace stays closed");
        require(new AgendaSearchState("\u00a0", false).expanded(), "nonbreaking space matches Java isBlank behavior");
        require(new AgendaSearchState("😀", false).expanded(), "supplementary code point stays visible");
        require(typed.clearQuery().equals(open), "clearing from an empty result keeps the field open and clears only its query");
        require(typed.clearQuery().edit("新搜索").expanded(), "a new term can be entered after clearing");
        require(closed.clearQuery().equals(closed), "clear is not a request to open an inactive search");
        System.out.println("PASS AgendaSearchStateCases (15 cases)");
    }

    private static void require(boolean condition, String scenario) {
        if (!condition) throw new AssertionError(scenario);
    }
}
