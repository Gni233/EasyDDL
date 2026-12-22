package app.easyddl.android;

import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import static app.easyddl.core.VisualMetrics.BUTTON_RADIUS;
import static app.easyddl.core.VisualMetrics.SPACING_MEDIUM;

/** A single agenda search view. MainActivity owns the state, not the view or the keyboard. */
final class AgendaSearchBar {
    interface Change {
        void apply(AgendaSearchState state, boolean refilter);
    }

    private final EditText search;
    private final ImageButton magnifier;
    private final Change change;
    private AgendaSearchState state;
    private boolean clearing;

    AgendaSearchBar(LinearLayout toolbar, Paper ui, EditText search, AgendaSearchState initial, Change onChange) {
        this.search = search;
        this.state = initial;
        this.change = onChange;
        search.setBackground(ui.fieldSurface(ui.colors.surface(), BUTTON_RADIUS));
        search.setContentDescription("搜索事项");
        search.setPaddingRelative(ui.dp(SPACING_MEDIUM), 0, ui.dp(SPACING_MEDIUM), 0);
        search.setMinimumHeight(ui.dp(48));
        ui.weight(toolbar, search);

        magnifier = new ImageButton(toolbar.getContext());
        magnifier.setColorFilter(ui.colors.muted());
        magnifier.setBackground(ui.touchSurface(Color.TRANSPARENT, BUTTON_RADIUS));
        magnifier.setOnClickListener(view -> toggle());
        toolbar.addView(magnifier, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        updatePresentation();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                if (clearing) return;
                state = state.edit(text.toString());
                change.apply(state, true);
            }
            @Override public void afterTextChanged(Editable text) { }
        });
    }

    private void updatePresentation() {
        boolean expanded = state.expanded();
        search.setVisibility(expanded ? View.VISIBLE : View.INVISIBLE);
        magnifier.setImageResource(expanded ? R.drawable.ic_search_close : R.drawable.ic_search);
        String label = expanded ? "关闭搜索" : "搜索事项";
        magnifier.setContentDescription(label);
        magnifier.setTooltipText(label);
        search.requestLayout();
    }

    int minimumLaneWidth() {
        int iconWidth = magnifier.getLayoutParams().width;
        if (!state.expanded()) return iconWidth;
        float hintWidth = android.text.Layout.getDesiredWidth(search.getHint(), search.getPaint());
        return iconWidth + search.getPaddingLeft() + search.getPaddingRight() + (int) Math.ceil(hintWidth);
    }

    /** Retry from the empty result without destroying the current toolbar or date controls. */
    void clearQuery() {
        state = state.clearQuery();
        clearing = true;
        try {
            search.setText(state.text());
        } finally {
            clearing = false;
        }
        updatePresentation();
        if (search.requestFocus()) {
            var keyboard = search.getContext().getSystemService(InputMethodManager.class);
            if (keyboard != null) keyboard.showSoftInput(search, 0);
        }
        change.apply(state, true);
    }

    private void toggle() {
        var keyboard = search.getContext().getSystemService(InputMethodManager.class);
        if (state.expanded()) {
            if (keyboard != null) keyboard.hideSoftInputFromWindow(search.getWindowToken(), 0);
            state = AgendaSearchState.closed();
            // Clearing the field must not report a second edit or re-open the search bar.
            clearing = true;
            try {
                search.setText("");
            } finally {
                clearing = false;
            }
            updatePresentation();
            change.apply(state, true);
        } else {
            state = state.open();
            updatePresentation();
            change.apply(state, false);
            if (search.requestFocus() && keyboard != null) keyboard.showSoftInput(search, 0);
        }
    }
}
