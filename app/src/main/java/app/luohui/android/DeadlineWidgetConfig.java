package app.luohui.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.widget.RadioButton;
import android.widget.RadioGroup;

public final class DeadlineWidgetConfig extends Activity {
    private static final String PREFERENCES = "deadline-widget-presets";
    private static final int PADDING_AND_HEADING = 34;
    private static final int ROW_HEIGHT = 24;
    private static final int DIVIDER_HEIGHT = 1;
    private Preset selection;

    enum Preset {
        COUNTDOWN(R.string.deadline_widget_countdown_preset, R.string.deadline_widget_countdown_description),
        SINGLE(R.string.deadline_widget_single_preset, R.string.deadline_widget_single_description),
        LIST(R.string.deadline_widget_list_preset, R.string.deadline_widget_list_description);

        final int label;
        final int description;

        Preset(int label, int description) {
            this.label = label;
            this.description = description;
        }

        boolean featured(int heightDp) {
            return this == COUNTDOWN && (heightDp == 0 || heightDp >= 78);
        }

        int rowLimit(int heightDp) {
            if (this != LIST) return 1;
            return heightDp == 0 ? 3 : Math.max(1, Math.min(3,
                    (heightDp - PADDING_AND_HEADING + DIVIDER_HEIGHT) / (ROW_HEIGHT + DIVIDER_HEIGHT)));
        }
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        int id = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        var result = new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        setResult(RESULT_CANCELED, result);
        var info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id);
        if (info == null || !DeadlineWidget.component(this).equals(info.provider)) {
            finish();
            return;
        }
        var ui = new Paper(this);
        var content = ui.column();
        content.setPadding(ui.dp(20), ui.dp(5), ui.dp(20), ui.dp(6));
        var choices = new RadioGroup(this);
        selection = saved == null ? preset(this, id) : readPreset(saved.getString("preset", ""));
        for (var option : Preset.values()) {
            var row = new RadioButton(this);
            row.setId(option.ordinal() + 1);
            String title = getString(option.label);
            var text = new SpannableString(title + "\n" + getString(option.description));
            int descriptionStart = title.length() + 1;
            text.setSpan(new RelativeSizeSpan(.82f), descriptionStart, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new ForegroundColorSpan(ui.colors.muted()), descriptionStart, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            row.setText(text);
            row.setTextColor(ui.colors.ink());
            row.setMinHeight(ui.dp(54));
            choices.addView(row);
        }
        choices.check(selection.ordinal() + 1);
        choices.setOnCheckedChangeListener((group, checked) -> {
            if (checked > 0) selection = Preset.values()[checked - 1];
        });
        ui.add(content, choices, 0);
        ui.add(content, ui.text(getString(R.string.deadline_widget_resize_hint), 13, ui.colors.muted(), false), 5);
        var dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.deadline_widget_settings)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, (window, choice) -> finish())
                .setPositiveButton(R.string.deadline_widget_save, (window, choice) -> {
                    preferences(this).edit().putString(Integer.toString(id), selection.name()).apply();
                    DeadlineWidget.requestRefresh(this);
                    setResult(RESULT_OK, result);
                    finish();
                })
                .setOnCancelListener(window -> finish())
                .show();
        ui.styleSettingsDialog(dialog);
    }

    @Override protected void onSaveInstanceState(Bundle saved) {
        super.onSaveInstanceState(saved);
        if (selection != null) saved.putString("preset", selection.name());
    }

    static PendingIntent open(Context context, int id) {
        var config = new Intent(context, DeadlineWidgetConfig.class)
                .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        return PendingIntent.getActivity(context, id, config, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static Preset preset(Context context, int id) {
        return readPreset(preferences(context).getString(Integer.toString(id), ""));
    }

    static void removePresets(Context context, int[] ids) {
        var edit = preferences(context).edit();
        for (int id : ids) edit.remove(Integer.toString(id));
        edit.apply();
    }

    private static Preset readPreset(String value) {
        for (var preset : Preset.values()) if (preset.name().equals(value)) return preset;
        return Preset.LIST;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }
}
