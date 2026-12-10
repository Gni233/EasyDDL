package app.easyddl.android;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import app.easyddl.core.AgendaSelection;
import app.easyddl.core.DeadlineBasis;
import app.easyddl.core.DeadlinePresentation;
import app.easyddl.core.WidgetAgenda;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

public final class DeadlineWidget extends AppWidgetProvider {
    static final String OPEN = "app.easyddl.android.OPEN_DEADLINE_WIDGET";
    private static final String REFRESH = "app.easyddl.android.REFRESH_DEADLINE_WIDGET";
    private static final String SCHEME = "easyddl-widget";
    private static final Pattern EVIDENCE_KEY = Pattern.compile("[0-9a-f]{64}");
    private static final ScheduledExecutorService UPDATES = Executors.newSingleThreadScheduledExecutor();
    private static final AtomicBoolean REFRESH_QUEUED = new AtomicBoolean();

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (REFRESH.equals(action) || Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) refreshFromBroadcast(context);
        else super.onReceive(context, intent);
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        refreshFromBroadcast(context);
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        refreshFromBroadcast(context);
    }

    @Override public void onDeleted(Context context, int[] ids) {
        DeadlineWidgetConfig.removePresets(context, ids);
    }

    @Override public void onDisabled(Context context) {
        // Serialize cancellation with an update that was already in flight when the last card was removed.
        refreshFromBroadcast(context);
    }

    private void refreshFromBroadcast(Context context) {
        Context app = context.getApplicationContext();
        var pending = goAsync();
        UPDATES.execute(() -> {
            try { refresh(app); }
            finally { pending.finish(); }
        });
    }

    static void requestRefresh(Context context) {
        if (!REFRESH_QUEUED.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        UPDATES.schedule(() -> {
            REFRESH_QUEUED.set(false);
            refresh(app);
        }, 200, TimeUnit.MILLISECONDS);
    }

    static ComponentName component(Context context) { return new ComponentName(context, DeadlineWidget.class); }

    static boolean placed(Context context) {
        return AppWidgetManager.getInstance(context).getAppWidgetIds(component(context)).length > 0;
    }

    private static void refresh(Context context) {
        try {
            var manager = AppWidgetManager.getInstance(context);
            var ids = manager.getAppWidgetIds(component(context));
            if (ids.length == 0) {
                var pending = refreshIntent(context, PendingIntent.FLAG_NO_CREATE);
                if (pending != null) context.getSystemService(AlarmManager.class).cancel(pending);
                return;
            }
            var zone = ZoneId.systemDefault();
            long now = System.currentTimeMillis();
            var rows = rows(context, now, zone);
            for (int id : ids) {
                int heightDp = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT);
                manager.updateAppWidget(id, render(context, id, DeadlineWidgetConfig.preset(context, id), heightDp, rows, now, zone));
            }
            manager.notifyAppWidgetViewDataChanged(ids, R.id.deadline_widget_list);
            scheduleBoundaryRefresh(context, rows, now, zone);
        } catch (RuntimeException unavailable) {
            Log.w("EasyDdl", "Desktop deadline widget update failed: " + unavailable.getClass().getSimpleName());
        }
    }

    static List<WidgetAgenda.Row> rows(Context context, long now, ZoneId zone) {
        var rules = new Preferences(context).itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        var candidates = new ArrayList<WidgetAgenda.Candidate>();
        try (var inbox = new InboxStore(context)) {
            for (var item : inbox.widgetDeadlineItems()) {
                var date = DeadlineBasis.effective(item.correctedDeadline(), () -> DeadlineBasis.source(item.due(), zone,
                        () -> inbox.recoveredDeadlineBasis(item, rules, roster).date()));
                boolean uncertain = item.attention() && item.correctedDeadline() == null;
                date = DeadlinePresentation.eligible(item.kind(), item.general().status(), uncertain, item.general().allDay(), date);
                if (date == null || date.approximate()) continue;
                var ref = inbox.itemRef(item.id());
                if (ref == null) continue;
                String title = item.title();
                if (!rules.rules().isEmpty()) title = rules.apply(inbox.itemFacts(item, roster, date.day())).title();
                candidates.add(new WidgetAgenda.Candidate(ref, title, item.kind(), "", date, item.general().status(), item.done(),
                        item.submitted(), uncertain, item.demo()));
            }
        }
        return WidgetAgenda.nextThree(candidates, now, zone);
    }

    static RemoteViews render(Context context, int widgetId, DeadlineWidgetConfig.Preset preset, int heightDp,
                              List<WidgetAgenda.Row> rows, long now, ZoneId zone) {
        // A 60dp host leaves less than the 24dp heading plus one normal row. Use a dedicated
        // one-row layout there instead of shrinking or clipping the normal heading layout.
        if (heightDp > 0 && heightDp < 78) return renderCompact(context, widgetId, rows);
        var view = new RemoteViews(context.getPackageName(), R.layout.deadline_widget);
        var openAgenda = openItem(context, null);
        view.setOnClickPendingIntent(R.id.deadline_widget_heading, openAgenda);
        view.setOnClickPendingIntent(R.id.deadline_widget_settings, DeadlineWidgetConfig.open(context, widgetId));
        String countdown = WidgetAgenda.countdown(rows, now, zone);
        boolean featured = preset.featured(heightDp) && !rows.isEmpty();
        view.setTextViewText(R.id.deadline_widget_countdown, countdown);
        view.setViewVisibility(R.id.deadline_widget_countdown, featured || countdown.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        view.setViewVisibility(R.id.deadline_widget_countdown_panel, featured ? View.VISIBLE : View.GONE);
        if (!rows.isEmpty()) {
            var first = rows.get(0);
            int accent = context.getColor(first.urgent() ? R.color.deadline_widget_urgent : R.color.deadline_widget_future);
            view.setTextColor(R.id.deadline_widget_countdown, accent);
            if (featured) {
                view.setTextViewText(R.id.deadline_widget_featured_time, countdown.isEmpty() ? first.deadlineLabel() : countdown);
                view.setTextViewText(R.id.deadline_widget_featured_title, first.title());
                view.setTextColor(R.id.deadline_widget_featured_time, accent);
                view.setTextColor(R.id.deadline_widget_featured_title, context.getColor(R.color.deadline_widget_body));
                view.setOnClickPendingIntent(R.id.deadline_widget_countdown_panel, openItem(context, first.ref()));
            }
        }
        view.setOnClickPendingIntent(R.id.deadline_widget_empty, openAgenda);
        view.setViewVisibility(R.id.deadline_widget_empty, rows.isEmpty() ? View.VISIBLE : View.GONE);
        // A short card drops to one full row instead of clipping a three-row list.
        boolean roomForList = heightDp == 0 || heightDp >= 82;
        boolean list = preset == DeadlineWidgetConfig.Preset.LIST && !rows.isEmpty() && roomForList;
        boolean single = !list && !featured && !rows.isEmpty();
        view.setViewVisibility(R.id.deadline_widget_list, list ? View.VISIBLE : View.GONE);
        view.setViewVisibility(R.id.deadline_widget_single, single ? View.VISIBLE : View.GONE);
        if (list) {
            view.setRemoteAdapter(R.id.deadline_widget_list, new Intent(context, DeadlineWidgetRows.class));
            view.setPendingIntentTemplate(R.id.deadline_widget_list,
                    PendingIntent.getActivity(context, 0, openIntent(context), PendingIntent.FLAG_MUTABLE));
        }
        if (single) {
            var row = rows.get(0);
            bindRow(context, view, row, true);
            view.setOnClickPendingIntent(R.id.deadline_widget_single, openItem(context, row.ref()));
        }
        return view;
    }

    private static RemoteViews renderCompact(Context context, int widgetId, List<WidgetAgenda.Row> rows) {
        var view = new RemoteViews(context.getPackageName(), R.layout.deadline_widget_compact);
        var openAgenda = openItem(context, null);
        view.setOnClickPendingIntent(R.id.deadline_widget_empty, openAgenda);
        view.setOnClickPendingIntent(R.id.deadline_widget_settings, DeadlineWidgetConfig.open(context, widgetId));
        boolean single = !rows.isEmpty();
        view.setViewVisibility(R.id.deadline_widget_single, single ? View.VISIBLE : View.GONE);
        view.setViewVisibility(R.id.deadline_widget_empty, single ? View.GONE : View.VISIBLE);
        if (single) {
            var row = rows.get(0);
            bindRow(context, view, row, true);
            view.setOnClickPendingIntent(R.id.deadline_widget_single, openItem(context, row.ref()));
        }
        return view;
    }

    static void bindRow(Context context, RemoteViews view, WidgetAgenda.Row row, boolean leading) {
        view.setTextViewText(R.id.deadline_widget_item_title, row.title());
        view.setTextViewText(R.id.deadline_widget_item_time, row.deadlineLabel());
        view.setTextColor(R.id.deadline_widget_item_title,
                context.getColor(leading ? R.color.deadline_widget_ink : R.color.deadline_widget_body));
        int time = row.urgent() ? R.color.deadline_widget_urgent
                : leading ? R.color.deadline_widget_future : R.color.deadline_widget_muted;
        view.setTextColor(R.id.deadline_widget_item_time, context.getColor(time));
        view.setTextViewTextSize(R.id.deadline_widget_item_title, TypedValue.COMPLEX_UNIT_SP, leading ? 15 : 14);
        view.setTextViewTextSize(R.id.deadline_widget_item_time, TypedValue.COMPLEX_UNIT_SP, leading ? 13 : 12);
        view.setContentDescription(R.id.deadline_widget_single,
                context.getString(R.string.deadline_widget_row_description, row.title(), row.deadlineLabel()));
    }

    private static void scheduleBoundaryRefresh(Context context, List<WidgetAgenda.Row> rows, long now, ZoneId zone) {
        long next = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        if (!rows.isEmpty()) {
            Long first = rows.get(0).deadline().exactTime();
            long hour = TimeUnit.HOURS.toMillis(1);
            if (first != null && first - now >= hour) next = Math.min(next, now + (first - now) % hour + 1_000);
        }
        for (var row : rows) {
            Long deadline = row.deadline().exactTime();
            if (deadline != null && deadline >= now) next = Math.min(next, deadline + 1_000);
        }
        context.getSystemService(AlarmManager.class).set(AlarmManager.RTC, next, refreshIntent(context, 0));
    }

    private static PendingIntent refreshIntent(Context context, int flags) {
        return PendingIntent.getBroadcast(context, 0, new Intent(context, DeadlineWidget.class).setAction(REFRESH),
                flags | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent openItem(Context context, AgendaSelection.Ref ref) {
        var intent = openIntent(context);
        if (ref != null) intent.setData(itemUri(ref));
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private static Intent openIntent(Context context) {
        return new Intent(context, MainActivity.class).setAction(OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    static Uri itemUri(AgendaSelection.Ref ref) {
        return new Uri.Builder().scheme(SCHEME).authority("item").appendPath(Long.toString(ref.id()))
                .appendPath(ref.evidenceKey()).build();
    }

    static AgendaSelection.Ref reference(Intent intent) {
        var uri = intent.getData();
        if (uri == null || !SCHEME.equals(uri.getScheme()) || !"item".equals(uri.getAuthority())) return null;
        var path = uri.getPathSegments();
        if (path.size() != 2 || !EVIDENCE_KEY.matcher(path.get(1)).matches()) return null;
        try {
            long id = Long.parseLong(path.get(0));
            return id <= 0 ? null : new AgendaSelection.Ref(id, path.get(1));
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
