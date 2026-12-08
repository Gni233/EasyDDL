package app.easyddl.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.widget.Toast;

final class DeadlineWidgetSetup {
    private DeadlineWidgetSetup() {}

    static void show(Activity activity, Paper ui) {
        var widgets = AppWidgetManager.getInstance(activity);
        if (!widgets.isRequestPinAppWidgetSupported()) {
            manual(activity, ui);
            return;
        }
        var styles = DeadlineWidget.Style.values();
        var labels = new String[styles.length];
        for (int i = 0; i < styles.length; i++) labels[i] = activity.getString(styles[i].label);
        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.deadline_widget_setup)
                .setItems(labels, (ignored, index) -> requestPin(activity, ui, widgets, styles[index]))
                .setNeutralButton(R.string.deadline_widget_view_setup, (ignored, choice) -> manual(activity, ui))
                .setNegativeButton(android.R.string.cancel, null);
        ui.styleSettingsDialog(dialog.show());
    }

    private static void manual(Activity activity, Paper ui) {
        var content = ui.column();
        content.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(12));
        ui.add(content, ui.text(activity.getString(R.string.deadline_widget_manual), 15, ui.colors.ink(), false), 0);
        var viewport = new android.widget.ScrollView(activity);
        viewport.addView(content);
        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.deadline_widget_setup)
                .setView(viewport).setPositiveButton(android.R.string.ok, null).show();
        ui.styleSettingsDialog(dialog);
    }

    private static void requestPin(Activity activity, Paper ui, AppWidgetManager widgets, DeadlineWidget.Style style) {
        boolean requested;
        try {
            requested = widgets.requestPinAppWidget(style.component(activity), null, null);
        } catch (IllegalStateException | SecurityException unavailable) {
            requested = false;
        }
        if (requested) Toast.makeText(activity, R.string.deadline_widget_awaiting_pin, Toast.LENGTH_SHORT).show();
        else manual(activity, ui);
    }
}
