package app.easyddl.android;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import app.easyddl.core.IntakeOverview;

import static app.easyddl.core.VisualMetrics.*;

final class IntakeReviewView {
    private IntakeReviewView() {}

    static void attach(Paper ui, LinearLayout parent, IntakeOverview overview, View details, IntakeChoices actions, boolean compact) {
        int gap = compact ? 4 : SPACING_SMALL;
        for (var field : overview.fields()) {
            var row = ui.row();
            row.setGravity(Gravity.TOP);
            var key = ui.text(field.name(), BODY_SIZE, ui.colors.muted(), false);
            key.setPadding(0, 0, ui.dp(SPACING_MEDIUM), 0);
            row.addView(key, new LinearLayout.LayoutParams(-2, -2));
            row.addView(ui.text(field.value(), BODY_SIZE, ui.colors.ink(), false),
                    new LinearLayout.LayoutParams(0, -2, 1f));
            ui.add(parent, row, gap);
        }
        if (!overview.note().isBlank()) {
            ui.add(parent, ui.text(overview.note(), CAPTION_SIZE, ui.colors.muted(), false), gap);
        }
        var disclosure = ui.quietButton("查看规则明细", (View.OnClickListener) null);
        details.setVisibility(View.GONE);
        disclosure.setOnClickListener(view -> {
            boolean open = details.getVisibility() != View.VISIBLE;
            details.setVisibility(open ? View.VISIBLE : View.GONE);
            disclosure.setText(open ? "收起规则明细" : "查看规则明细");
        });
        disclosure.setTextColor(ui.colors.muted());
        actions.addView(disclosure);
    }
}
