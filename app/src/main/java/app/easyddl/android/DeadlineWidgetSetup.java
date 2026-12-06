package app.easyddl.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.widget.Toast;

final class DeadlineWidgetSetup {
    private DeadlineWidgetSetup() {}

    static void show(Activity activity, Paper ui) {
        var widgets = AppWidgetManager.getInstance(activity);
        var dialog = manual(activity, ui);
        if (widgets.isRequestPinAppWidgetSupported()) {
            dialog.setNegativeButton(android.R.string.cancel, null);
            dialog.setPositiveButton(R.string.deadline_widget_add_to_home, (ignored, choice) -> requestPin(activity, ui, widgets));
        } else {
            dialog.setPositiveButton(android.R.string.ok, null);
        }
        ui.styleSettingsDialog(dialog.show());
    }

    private static AlertDialog.Builder manual(Activity activity, Paper ui) {
        var content = ui.column();
        content.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(12));
        ui.add(content, ui.text(activity.getString(R.string.deadline_widget_manual), 15, ui.colors.ink(), false), 0);
        var viewport = new android.widget.ScrollView(activity);
        viewport.addView(content);
        return new AlertDialog.Builder(activity).setTitle(R.string.deadline_widget_title).setView(viewport);
    }

    private static void requestPin(Activity activity, Paper ui, AppWidgetManager widgets) {
        boolean requested;
        try {
            requested = widgets.requestPinAppWidget(DeadlineWidget.component(activity), null, null);
        } catch (IllegalStateException | SecurityException unavailable) {
            requested = false;
        }
        if (requested) Toast.makeText(activity, R.string.deadline_widget_awaiting_pin, Toast.LENGTH_SHORT).show();
        else ui.styleSettingsDialog(manual(activity, ui).setPositiveButton(android.R.string.ok, null).show());
    }
}
