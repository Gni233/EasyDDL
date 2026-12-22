package app.easyddl.android;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import app.easyddl.core.AgendaSelection;
import app.easyddl.core.DeadlineBasis;
import app.easyddl.core.DeadlinePresentation;
import app.easyddl.core.WidgetAgenda;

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
        COUNTDOWN(Countdown.class, R.string.deadline_widget_countdown_preset, DeadlineWidgetDisplay.Mode.COUNTDOWN),
        NEXT(Next.class, R.string.deadline_widget_single_preset, DeadlineWidgetDisplay.Mode.NEXT),
        LIST(DeadlineWidget.class, R.string.deadline_widget_list_preset, DeadlineWidgetDisplay.Mode.LIST);

        final Class<? extends DeadlineWidget> receiver;
        final int label;
        final DeadlineWidgetDisplay.Mode mode;

        Style(Class<? extends DeadlineWidget> receiver, int label, DeadlineWidgetDisplay.Mode mode) {
            this.receiver = receiver;
            this.label = label;
            this.mode = mode;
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && AppWidgetManager.ACTION_APPWIDGET_RESTORED.equals(action)) {
            var oldIds = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_OLD_IDS);
            var newIds = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS);
            if (DeadlineWidgetRestore.hasMapping(oldIds, newIds)) {
                // The platform normally calls onRestored followed by onUpdate. Handle them as one
                // queued update so the launcher can only clear its restore placeholder after rendering.
                refreshFromBroadcast(context, new ComponentName(context, getClass()), newIds);
            }
            return;
        }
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
        refreshFromBroadcast(context, null, null);
    }

    private void refreshFromBroadcast(Context context, ComponentName restoredProvider, int[] restoredIds) {
        Context app = context.getApplicationContext();
        var pending = goAsync();
        UPDATES.execute(() -> {
            try { refresh(app, restoredProvider, restoredIds); }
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
        refresh(context, null, null);
    }

    private static void refresh(Context context, ComponentName restoredProvider, int[] restoredIds) {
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
                for (int id : ids) {
                    var options = manager.getAppWidgetOptions(id);
                    var layout = DeadlineWidgetLayout.forHost(style.mode,
                            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
                            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT));
                    manager.updateAppWidget(id, render(context, style, rows, now, zone, layout));
                }
                if (style == Style.LIST) manager.notifyAppWidgetViewDataChanged(ids, R.id.deadline_widget_list);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && style.component(context).equals(restoredProvider)) {
                    var completed = new Bundle();
                    completed.putBoolean(AppWidgetManager.OPTION_APPWIDGET_RESTORE_COMPLETED, true);
                    // updateAppWidgetOptions merges this flag with launcher-owned dimensions.
                    for (int id : DeadlineWidgetRestore.renderedIds(restoredIds, ids)) {
                        manager.updateAppWidgetOptions(id, completed);
                    }
                }
            }
            scheduleBoundaryRefresh(context, rows, now, zone);
        } catch (RuntimeException unavailable) {
            Log.w("EasyDdl", "Desktop deadline widget update failed: " + unavailable.getClass().getSimpleName());
        }
    }

    static List<WidgetAgenda.Row> rows(Context context, long now, ZoneId zone) {
        var rules = new Preferences(context).itemRules();
        boolean titleRules = !rules.rules().isEmpty();
        var roster = CourseChatGroups.roster(context);
        var deadlineRoster = titleRules ? roster : null;
        var candidates = new ArrayList<WidgetAgenda.Candidate>();
        try (var inbox = new InboxStore(context)) {
            for (var item : inbox.widgetDeadlineItems()) {
                var date = DeadlineBasis.effective(item.correctedDeadline(), () -> DeadlineBasis.source(item.due(), zone,
                        () -> inbox.recoveredDeadlineBasis(item, rules, deadlineRoster).date()));
                boolean uncertain = item.attention() && item.correctedDeadline() == null;
                date = DeadlinePresentation.eligible(item.kind(), item.general().status(), uncertain, item.general().allDay(), date);
                if (date == null || date.approximate()) continue;
                var ref = inbox.itemRef(item.id());
                if (ref == null) continue;
                var facts = inbox.itemFacts(item, roster, date.day());
                String title = titleRules ? rules.apply(facts).title() : item.title();
                candidates.add(new WidgetAgenda.Candidate(ref, title, item.kind(), facts.course(), date, item.general().status(), item.done(),
                        item.submitted(), uncertain, item.demo()));
            }
        }
        return WidgetAgenda.upcoming(candidates, now, zone);
    }

    private static RemoteViews render(Context context, Style style, List<WidgetAgenda.Row> rows, long now, ZoneId zone,
                                      DeadlineWidgetLayout.Profile layout) {
        var view = new RemoteViews(context.getPackageName(),
                style == Style.NEXT ? R.layout.deadline_widget_next : R.layout.deadline_widget);
        var openAgenda = openItem(context, null);
        view.setOnClickPendingIntent(R.id.deadline_widget_heading, openAgenda);
        String countdown = WidgetAgenda.countdown(rows, now, zone);
        var display = DeadlineWidgetDisplay.select(style.mode, rows.size(), countdown);
        // The header opens the agenda; expose it as one named action with the untruncated countdown.
        view.setContentDescription(R.id.deadline_widget_heading, display.headerCountdown()
                ? context.getString(R.string.deadline_widget_open_with_countdown, countdown)
                : context.getString(R.string.deadline_widget_open_agenda));
        view.setContentDescription(R.id.deadline_widget_empty,
                context.getString(R.string.deadline_widget_empty_open_agenda));
        view.setTextViewText(R.id.deadline_widget_countdown, countdown);
        view.setViewVisibility(R.id.deadline_widget_countdown, display.headerCountdown() ? View.VISIBLE : View.INVISIBLE);
        view.setOnClickPendingIntent(R.id.deadline_widget_empty, openAgenda);
        view.setViewVisibility(R.id.deadline_widget_empty, display.body() == DeadlineWidgetDisplay.Body.EMPTY ? View.VISIBLE : View.GONE);
        if (style == Style.NEXT) {
            boolean single = display.body() == DeadlineWidgetDisplay.Body.SINGLE;
            view.setViewVisibility(R.id.deadline_widget_single, single ? View.VISIBLE : View.GONE);
            if (single) {
                var row = rows.get(0);
                view.setTextColor(R.id.deadline_widget_countdown, deadlineColor(context, row));
                bindRow(context, view, row, true, layout);
                view.setOnClickPendingIntent(R.id.deadline_widget_single, openItem(context, row.ref()));
            }
            return view;
        }
        boolean featured = display.body() == DeadlineWidgetDisplay.Body.FEATURED;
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
                var details = details(context, first);
                view.setTextViewText(R.id.deadline_widget_featured_detail, details);
                view.setViewVisibility(R.id.deadline_widget_featured_detail,
                        layout.details() && !details.isEmpty() ? View.VISIBLE : View.GONE);
                view.setContentDescription(R.id.deadline_widget_countdown_panel, spoken(context, first, countdown, details));
                view.setOnClickPendingIntent(R.id.deadline_widget_countdown_panel, openItem(context, first.ref()));
            }
        }
        boolean list = display.body() == DeadlineWidgetDisplay.Body.LIST;
        view.setViewVisibility(R.id.deadline_widget_list, list ? View.VISIBLE : View.GONE);
        if (list) {
            // Android keys collection factories by the Intent filter, not its extras. Keep the
            // compact and roomy factories separate when two differently-sized widgets coexist.
            var adapter = new Intent(context, DeadlineWidgetRows.class)
                    .setData(Uri.parse(SCHEME + "://rows/" + (layout.details() ? "roomy" : "compact")
                            + "/" + layout.timeWidthDp()))
                    .putExtra(DeadlineWidgetRows.EXTRA_DETAILS, layout.details())
                    .putExtra(DeadlineWidgetRows.EXTRA_TIME_WIDTH_DP, layout.timeWidthDp());
            view.setRemoteAdapter(R.id.deadline_widget_list, adapter);
            view.setPendingIntentTemplate(R.id.deadline_widget_list,
                    PendingIntent.getActivity(context, 0, openIntent(context), PendingIntent.FLAG_MUTABLE));
        }
        return view;
    }

    private static int deadlineColor(Context context, WidgetAgenda.Row row) {
        return context.getColor(row.urgent() ? R.color.deadline_widget_urgent : R.color.deadline_widget_future);
    }

    private static String details(Context context, WidgetAgenda.Row row) {
        String course = DeadlineWidgetLayout.courseDetail(row.title(), row.scope());
        if (!row.urgent()) return course;
        String status = context.getString(R.string.deadline_widget_urgent_spoken);
        return course.isEmpty() ? status : context.getString(R.string.deadline_widget_detail_pair, course, status);
    }

    private static String spoken(Context context, WidgetAgenda.Row row, String countdown, String details) {
        String primary = countdown.isEmpty()
                ? context.getString(R.string.deadline_widget_row_description, row.title(), row.deadlineLabel())
                : context.getString(R.string.deadline_widget_countdown_description_spoken, row.title(), countdown, row.deadlineLabel());
        // Speak the full date and course regardless of whether these fit visually.
        return details.isEmpty() ? primary
                : context.getString(R.string.deadline_widget_spoken_with_detail, primary, details);
    }

    static void bindRow(Context context, RemoteViews view, WidgetAgenda.Row row, boolean leading,
                        DeadlineWidgetLayout.Profile layout) {
        view.setTextViewText(R.id.deadline_widget_item_title, row.title());
        view.setTextViewText(R.id.deadline_widget_item_time, row.deadlineLabel());
        view.setTextColor(R.id.deadline_widget_item_title,
                context.getColor(leading ? R.color.deadline_widget_ink : R.color.deadline_widget_body));
        int time = row.urgent() ? R.color.deadline_widget_urgent
                : leading ? R.color.deadline_widget_future : R.color.deadline_widget_muted;
        view.setTextColor(R.id.deadline_widget_item_time, context.getColor(time));
        // Reapply all dimensions/details when the launcher recycles collection rows.
        boolean large = leading && view.getLayoutId() != R.layout.deadline_widget_next;
        var metrics = context.getResources().getDisplayMetrics();
        view.setInt(R.id.deadline_widget_item_time, "setMaxWidth", Math.round(layout.timeWidthDp() * metrics.density));
        String details = details(context, row);
        view.setTextViewText(R.id.deadline_widget_item_detail, details);
        view.setViewVisibility(R.id.deadline_widget_item_detail,
                layout.details() && !details.isEmpty() ? View.VISIBLE : View.GONE);
        view.setTextViewTextSize(R.id.deadline_widget_item_title, TypedValue.COMPLEX_UNIT_PX,
                Math.min(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, large ? 15 : 14, metrics), 17 * metrics.density));
        view.setTextViewTextSize(R.id.deadline_widget_item_time, TypedValue.COMPLEX_UNIT_PX,
                Math.min(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, large ? 13 : 12, metrics), 14 * metrics.density));
        view.setTextViewTextSize(R.id.deadline_widget_item_detail, TypedValue.COMPLEX_UNIT_PX,
                Math.min(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11, metrics), 12 * metrics.density));
        view.setContentDescription(R.id.deadline_widget_single, spoken(context, row, "", details));
    }

    private static void scheduleBoundaryRefresh(Context context, List<WidgetAgenda.Row> rows, long now, ZoneId zone) {
        var deadlines = new ArrayList<Long>(rows.size());
        for (var row : rows) deadlines.add(row.deadline().exactTime());
        long next = DeadlineWidgetRefresh.next(now, zone, deadlines);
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
