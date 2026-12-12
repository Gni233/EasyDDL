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

public class DeadlineWidget extends AppWidgetProvider {
    public static final class Countdown extends DeadlineWidget {}
    public static final class Next extends DeadlineWidget {}

    enum Style {
        COUNTDOWN(Countdown.class, R.string.deadline_widget_countdown_preset),
        NEXT(Next.class, R.string.deadline_widget_single_preset),
        LIST(DeadlineWidget.class, R.string.deadline_widget_list_preset);

        final Class<? extends DeadlineWidget> receiver;
        final int label;

        Style(Class<? extends DeadlineWidget> receiver, int label) {
            this.receiver = receiver;
            this.label = label;
        }

        ComponentName component(Context context) { return new ComponentName(context, receiver); }
    }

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

    static boolean placed(Context context) {
        var manager = AppWidgetManager.getInstance(context);
        for (var style : Style.values()) {
            if (manager.getAppWidgetIds(style.component(context)).length > 0) return true;
        }
        return false;
    }

    private static void refresh(Context context) {
        try {
            var manager = AppWidgetManager.getInstance(context);
            var widgets = new java.util.EnumMap<Style, int[]>(Style.class);
            for (var style : Style.values()) {
                var ids = manager.getAppWidgetIds(style.component(context));
                if (ids.length > 0) widgets.put(style, ids);
            }
            if (widgets.isEmpty()) {
                var pending = refreshIntent(context, PendingIntent.FLAG_NO_CREATE);
                if (pending != null) context.getSystemService(AlarmManager.class).cancel(pending);
                return;
            }
            var zone = ZoneId.systemDefault();
            long now = System.currentTimeMillis();
            var rows = rows(context, now, zone);
            for (var widget : widgets.entrySet()) {
                var style = widget.getKey();
                var ids = widget.getValue();
                manager.updateAppWidget(ids, render(context, style, rows, now, zone));
                if (style == Style.LIST) manager.notifyAppWidgetViewDataChanged(ids, R.id.deadline_widget_list);
            }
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
        return WidgetAgenda.upcoming(candidates, now, zone);
    }

    private static RemoteViews render(Context context, Style style, List<WidgetAgenda.Row> rows, long now, ZoneId zone) {
        var view = new RemoteViews(context.getPackageName(),
                style == Style.NEXT ? R.layout.deadline_widget_next : R.layout.deadline_widget);
        var openAgenda = openItem(context, null);
        view.setOnClickPendingIntent(R.id.deadline_widget_heading, openAgenda);
        String countdown = WidgetAgenda.countdown(rows, now, zone);
        boolean featured = style == Style.COUNTDOWN && !rows.isEmpty();
        view.setTextViewText(R.id.deadline_widget_countdown, countdown);
        view.setViewVisibility(R.id.deadline_widget_countdown, featured || countdown.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        view.setOnClickPendingIntent(R.id.deadline_widget_empty, openAgenda);
        view.setViewVisibility(R.id.deadline_widget_empty, rows.isEmpty() ? View.VISIBLE : View.GONE);
        if (style == Style.NEXT) {
            view.setViewVisibility(R.id.deadline_widget_single, rows.isEmpty() ? View.GONE : View.VISIBLE);
            if (!rows.isEmpty()) {
                var row = rows.get(0);
                view.setTextColor(R.id.deadline_widget_countdown, deadlineColor(context, row));
                bindRow(context, view, row, true);
                view.setOnClickPendingIntent(R.id.deadline_widget_single, openItem(context, row.ref()));
            }
            return view;
        }
        view.setViewVisibility(R.id.deadline_widget_countdown_panel, featured ? View.VISIBLE : View.GONE);
        if (!rows.isEmpty()) {
            var first = rows.get(0);
            int accent = deadlineColor(context, first);
            view.setTextColor(R.id.deadline_widget_countdown, accent);
            if (featured) {
                view.setTextViewText(R.id.deadline_widget_featured_time, countdown.isEmpty() ? first.deadlineLabel() : countdown);
                view.setTextViewText(R.id.deadline_widget_featured_title, first.title());
                view.setTextColor(R.id.deadline_widget_featured_time, accent);
                view.setTextColor(R.id.deadline_widget_featured_title, context.getColor(R.color.deadline_widget_body));
                view.setOnClickPendingIntent(R.id.deadline_widget_countdown_panel, openItem(context, first.ref()));
            }
        }
        boolean list = style == Style.LIST && !rows.isEmpty();
        view.setViewVisibility(R.id.deadline_widget_list, list ? View.VISIBLE : View.GONE);
        if (list) {
            view.setRemoteAdapter(R.id.deadline_widget_list, new Intent(context, DeadlineWidgetRows.class));
            view.setPendingIntentTemplate(R.id.deadline_widget_list,
                    PendingIntent.getActivity(context, 0, openIntent(context), PendingIntent.FLAG_MUTABLE));
        }
        return view;
    }

    private static int deadlineColor(Context context, WidgetAgenda.Row row) {
        return context.getColor(row.urgent() ? R.color.deadline_widget_urgent : R.color.deadline_widget_future);
    }

    static void bindRow(Context context, RemoteViews view, WidgetAgenda.Row row, boolean leading) {
        view.setTextViewText(R.id.deadline_widget_item_title, row.title());
        view.setTextViewText(R.id.deadline_widget_item_time, row.deadlineLabel());
        view.setTextColor(R.id.deadline_widget_item_title,
                context.getColor(leading ? R.color.deadline_widget_ink : R.color.deadline_widget_body));
        int time = row.urgent() ? R.color.deadline_widget_urgent
                : leading ? R.color.deadline_widget_future : R.color.deadline_widget_muted;
        view.setTextColor(R.id.deadline_widget_item_time, context.getColor(time));
        // Recycled list rows need both the leading and ordinary sizes reapplied.
        // Cap at the height that still leaves a full baseline in a 24dp widget row.
        boolean large = leading && view.getLayoutId() == R.layout.deadline_widget_row;
        var metrics = context.getResources().getDisplayMetrics();
        view.setTextViewTextSize(R.id.deadline_widget_item_title, TypedValue.COMPLEX_UNIT_PX,
                Math.min(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, large ? 15 : 14, metrics), 17 * metrics.density));
        view.setTextViewTextSize(R.id.deadline_widget_item_time, TypedValue.COMPLEX_UNIT_PX,
                Math.min(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, large ? 13 : 12, metrics), 14 * metrics.density));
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
