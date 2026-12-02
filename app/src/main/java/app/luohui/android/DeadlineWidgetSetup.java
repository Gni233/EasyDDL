package app.luohui.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.widget.Toast;

final class DeadlineWidgetSetup {
    private DeadlineWidgetSetup() {}

    static void show(Activity activity) {
        var widgets = AppWidgetManager.getInstance(activity);
        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.deadline_widget_title).setMessage(R.string.deadline_widget_manual);
        if (widgets.isRequestPinAppWidgetSupported()) {
            dialog.setNegativeButton(android.R.string.cancel, null);
            dialog.setPositiveButton(R.string.deadline_widget_add_to_home, (ignored, choice) -> requestPin(activity, widgets));
        } else {
            dialog.setPositiveButton(android.R.string.ok, null);
        }
        dialog.show();
    }

    private static void requestPin(Activity activity, AppWidgetManager widgets) {
        boolean requested;
        try {
            requested = widgets.requestPinAppWidget(DeadlineWidget.component(activity), null, null);
        } catch (IllegalStateException | SecurityException unavailable) {
            requested = false;
        }
        if (requested) Toast.makeText(activity, R.string.deadline_widget_awaiting_pin, Toast.LENGTH_SHORT).show();
        else new AlertDialog.Builder(activity).setTitle(R.string.deadline_widget_title).setMessage(R.string.deadline_widget_manual)
                .setPositiveButton(android.R.string.ok, null).show();
    }
}
