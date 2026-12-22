package app.easyddl.android;

import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

import app.easyddl.core.WidgetAgenda;

import java.time.ZoneId;
import java.util.List;

/** Lets the launcher lay out rows using the space it actually assigned to the widget. */
public final class DeadlineWidgetRows extends RemoteViewsService {
    static final String EXTRA_DETAILS = "deadline_widget_details";
    static final String EXTRA_TIME_WIDTH_DP = "deadline_widget_time_width_dp";

    @Override public RemoteViewsFactory onGetViewFactory(Intent intent) {
        var profile = new DeadlineWidgetLayout.Profile(intent.getBooleanExtra(EXTRA_DETAILS, false),
                intent.getIntExtra(EXTRA_TIME_WIDTH_DP, DeadlineWidgetLayout.COMPACT_TIME_DP));
        return new RemoteViewsFactory() {
            private volatile List<WidgetAgenda.Row> rows = List.of();

            @Override public void onCreate() {}

            @Override public void onDataSetChanged() {
                rows = DeadlineWidget.rows(getApplicationContext(), System.currentTimeMillis(), ZoneId.systemDefault());
            }

            @Override public void onDestroy() { rows = List.of(); }
            @Override public int getCount() { return rows.size(); }
            @Override public int getViewTypeCount() { return 1; }
            @Override public long getItemId(int position) {
                var row = rowAt(position);
                return row == null ? android.widget.AdapterView.INVALID_ROW_ID : row.ref().id();
            }
            private WidgetAgenda.Row rowAt(int position) {
                // The launcher can still ask for an old position while a submission removes a row.
                var current = rows;
                return position >= 0 && position < current.size() ? current.get(position) : null;
            }
            @Override public boolean hasStableIds() { return true; }
            @Override public RemoteViews getLoadingView() { return null; }

            @Override public RemoteViews getViewAt(int position) {
                var row = rowAt(position);
                if (row == null) return null;
                var view = new RemoteViews(getPackageName(), profile.details()
                        ? R.layout.deadline_widget_row : R.layout.deadline_widget_row_compact);
                DeadlineWidget.bindRow(getApplicationContext(), view, row, position == 0, profile);
                view.setOnClickFillInIntent(R.id.deadline_widget_single, new Intent().setData(DeadlineWidget.itemUri(row.ref())));
                return view;
            }
        };
    }
}
