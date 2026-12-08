package app.easyddl.android;

import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

import app.easyddl.core.WidgetAgenda;

import java.time.ZoneId;
import java.util.List;

/** Lets the launcher lay out rows using the space it actually assigned to the widget. */
public final class DeadlineWidgetRows extends RemoteViewsService {
    @Override public RemoteViewsFactory onGetViewFactory(Intent intent) {
        return new RemoteViewsFactory() {
            private List<WidgetAgenda.Row> rows = List.of();

            @Override public void onCreate() {}

            @Override public void onDataSetChanged() {
                rows = DeadlineWidget.rows(getApplicationContext(), System.currentTimeMillis(), ZoneId.systemDefault());
            }

            @Override public void onDestroy() { rows = List.of(); }
            @Override public int getCount() { return rows.size(); }
            @Override public int getViewTypeCount() { return 1; }
            @Override public long getItemId(int position) { return rows.get(position).ref().id(); }
            @Override public boolean hasStableIds() { return true; }
            @Override public RemoteViews getLoadingView() { return null; }

            @Override public RemoteViews getViewAt(int position) {
                var row = rows.get(position);
                var view = new RemoteViews(getPackageName(), R.layout.deadline_widget_row);
                DeadlineWidget.bindRow(getApplicationContext(), view, row, position == 0);
                view.setOnClickFillInIntent(R.id.deadline_widget_single, new Intent().setData(DeadlineWidget.itemUri(row.ref())));
                return view;
            }
        };
    }
}
