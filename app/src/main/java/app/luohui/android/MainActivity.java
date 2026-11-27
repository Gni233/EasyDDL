package app.luohui.android;

import app.luohui.core.Intake;
import app.luohui.core.Timeline;
import app.luohui.core.CourseLinks;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final Intake.Kind[] KINDS = Intake.Kind.values();
    private static final DateTimeFormatter SAMPLE_DATE = DateTimeFormatter.ofPattern("M月d日");
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private Paper ui;
    private Preferences preferences;
    private InboxStore store;
    private ModelClient model;
    private LinearLayout root;
    private ScrollView scroll;
    private LinearLayout timeline;
    private LinearLayout dateStrip;
    private HorizontalScrollView dateScroll;
    private Button allDates;
    private LocalDate dayFilter;
    private List<Timeline.Day> previousDays = java.util.Collections.emptyList();
    private Intake.Kind category;
    private Intake.Source source;
    private String query = "";
    private long openedId = -1;
    private boolean settingsOpen;
    private boolean learning;
    private long learnAfter;
    private int itemLimit = 60;
    private int inboxScroll;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = () -> {
        if (!isDestroyed() && !isFinishing()) {
            if (!settingsOpen && openedId < 0 && timeline != null) renderTimeline();
            else render(true);
            learnHomework();
        }
    };
    private final Runnable changes = () -> {
        main.removeCallbacks(refresh);
        main.post(refresh);
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new Paper(this);
        preferences = new Preferences(this);
        store = new InboxStore(this);
        model = new ModelClient(this);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        root = ui.column();
        root.setBackgroundColor(Paper.BACKGROUND);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        setContentView(root);
        InboxStore.subscribe(changes);
        if (saved != null) {
            openedId = saved.getLong("openedId", -1);
            settingsOpen = saved.getBoolean("settings");
            String savedKind = saved.getString("category");
            if (savedKind != null) category = Intake.Kind.valueOf(savedKind);
            String savedSource = saved.getString("source");
            if (savedSource != null) source = Intake.Source.valueOf(savedSource);
            query = saved.getString("query", "");
            inboxScroll = saved.getInt("inboxScroll");
            String savedDay = saved.getString("dayFilter");
            if (savedDay != null) dayFilter = LocalDate.parse(savedDay);
        } else {
            handleIntent(getIntent());
        }
        render(false);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        render(false);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putLong("openedId", openedId);
        out.putBoolean("settings", settingsOpen);
        if (category != null) out.putString("category", category.name());
        if (source != null) out.putString("source", source.name());
        out.putString("query", query);
        out.putInt("inboxScroll", inboxScroll);
        if (dayFilter != null) out.putString("dayFilter", dayFilter.toString());
    }

    @Override protected void onResume() {
        super.onResume();
        render(true);
        Reminders.schedule(this);
        learnHomework();
    }

    @Override protected void onDestroy() {
        InboxStore.unsubscribe(changes);
        main.removeCallbacks(refresh);
        executor.shutdown();
        store.close();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (settingsOpen || openedId >= 0) {
            settingsOpen = false;
            openedId = -1;
            render(false);
        } else {
            super.onBackPressed();
        }
    }

    private void handleIntent(Intent intent) {
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            CharSequence share = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
            getWindow().getDecorView().post(() -> importDialog(share == null ? "" : share.toString(), subject));
            setIntent(new Intent(this, MainActivity.class));
        } else if (intent.hasExtra(Reminders.OPEN_ENTRY)) {
            settingsOpen = false;
            openedId = intent.getLongExtra(Reminders.OPEN_ENTRY, -1);
        }
    }

    private void render(boolean keepScroll) {
        boolean home = !settingsOpen && openedId < 0;
        int oldY = keepScroll && scroll != null ? scroll.getScrollY() : home ? inboxScroll : 0;
        root.removeAllViews();
        timeline = null;
        dateScroll = null;

        LinearLayout masthead = ui.row();
        masthead.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(8));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_luohui);
        masthead.addView(logo, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));
        TextView brand = ui.text("轻松汇", 20, Paper.INK, true);
        brand.setPadding(ui.dp(9), 0, 0, 0);
        ui.weight(masthead, brand);
        if (openedId >= 0) ui.marginButton(masthead, ui.button("返回", false, this::onBackPressed));
        else if (!settingsOpen) ui.marginButton(masthead, ui.button("导入", true, () -> importDialog("", "")));
        ui.add(root, masthead, 0);
        ui.line(root, 0);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        if (home) scroll.setOnScrollChangeListener((view, x, y, beforeX, beforeY) -> inboxScroll = y);
        LinearLayout contents = ui.column();
        contents.setPadding(ui.dp(19), ui.dp(18), ui.dp(19), ui.dp(26));
        scroll.addView(contents, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        InboxStore.Entry entry = openedId >= 0 ? store.find(openedId) : null;
        if (settingsOpen) settings(contents);
        else if (entry != null) detail(contents, entry);
        else {
            openedId = -1;
            inbox(contents);
        }
        if (openedId < 0) {
            ui.line(root, 0);
            LinearLayout navigation = ui.row();
            navigation.setPadding(ui.dp(19), ui.dp(7), ui.dp(19), ui.dp(8));
            ui.weight(navigation, ui.button("收件箱", !settingsOpen, () -> { settingsOpen = false; render(false); }));
            var preferencesButton = ui.button("设置", settingsOpen, () -> { settingsOpen = true; render(false); });
            var settingsLayout = new LinearLayout.LayoutParams(0, -2, 1);
            settingsLayout.leftMargin = ui.dp(8);
            navigation.addView(preferencesButton, settingsLayout);
            ui.add(root, navigation, 0);
        }
        ScrollView target = scroll;
        if (oldY > 0) target.post(() -> target.scrollTo(0, oldY));
    }

    private void inbox(LinearLayout body) {
        LinearLayout heading = ui.row();
        ui.weight(heading, ui.text("收件箱", 32, Paper.INK, true));
        ui.add(body, heading, 0);
        boolean active = preferences.capturing() && listenerGranted();
        ui.add(body, ui.text(active ? captureStatus() : "通知采集未开启", 12, Paper.MUTED, false), 4);
        EditText search = field("搜索事项", query, 1);
        search.setSingleLine(true);
        search.setBackground(ui.shape(Paper.SURFACE, Paper.BORDER, 11));
        search.setContentDescription("搜索事项");
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                query = text.toString();
                itemLimit = 60;
                renderTimeline();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        ui.add(body, search, 15);
        ui.add(body, filters(), 11);
        var filter = new Spinner(this);
        var names = new ArrayList<String>();
        names.add("全部来源");
        for (Intake.Source value : Intake.Source.values()) names.add(value.label);
        filter.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        filter.setContentDescription("筛选信息源");
        filter.setSelection(source == null ? 0 : source.ordinal() + 1);
        filter.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                Intake.Source next = position == 0 ? null : Intake.Source.values()[position - 1];
                if (next == source) return;
                source = next;
                itemLimit = 60;
                renderTimeline();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        ui.add(body, filter, 6);
        LinearLayout axis = ui.row();
        axis.setBackground(ui.shape(Paper.SURFACE, Paper.BORDER, 13));
        axis.setPadding(ui.dp(6), ui.dp(3), ui.dp(4), ui.dp(3));
        allDates = ui.button("全部日期", false, () -> { dayFilter = null; itemLimit = 60; renderTimeline(); });
        axis.addView(allDates);
        dateScroll = new HorizontalScrollView(this);
        dateScroll.setHorizontalScrollBarEnabled(false);
        dateScroll.setContentDescription("横向日期时间轴");
        dateStrip = ui.row();
        dateScroll.addView(dateStrip);
        axis.addView(dateScroll, new LinearLayout.LayoutParams(0, ui.dp(63), 1));
        ui.add(body, axis, 7);
        timeline = ui.column();
        ui.add(body, timeline, 8);
        renderTimeline();
    }

    private void renderTimeline() {
        if (timeline == null) return;
        timeline.removeAllViews();
        String needle = Intake.normalize(query);
        List<InboxStore.Entry> items = store.all();
        List<InboxStore.Entry> filtered = new ArrayList<>();
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        for (InboxStore.Entry item : items) {
            if ((category == null || category == item.kind()) && (needle.isEmpty() || Intake.normalize(item.title()).contains(needle))
                    && (source == null || store.evidence(item.id()).stream().anyMatch(record -> record.source() == source))) filtered.add(item);
        }
        List<Timeline.Point> points = new ArrayList<>();
        for (var item : filtered) points.add(Timeline.point(item.due(), item.updated(), zone));
        renderDateStrip(Timeline.days(points), today);
        if (dayFilter != null) filtered.removeIf(item -> !Timeline.point(item.due(), item.updated(), zone).day().equals(dayFilter));
        if (filtered.isEmpty()) {
            LinearLayout empty = ui.panel(Paper.SIDEBAR);
            ui.add(empty, ui.text(items.isEmpty() ? "还没有收录的事项" : "这个类型暂无事项", 17, Paper.MAROON, true), 0);
            if (items.isEmpty()) {
                ui.add(empty, ui.text("开启系统通知采集，或从其他应用分享文字和链接到轻松汇。", 13, Paper.MUTED, false), 4);
                LinearLayout controls = ui.row();
                controls.addView(ui.button("体验示例", false, this::loadDemo));
                ui.add(empty, controls, 8);
            }
            ui.add(timeline, empty, 8);
            return;
        }
        int shown = Math.min(itemLimit, filtered.size());
        for (int i = 0; i < shown; i++) {
            var item = filtered.get(i);
            var point = Timeline.point(item.due(), item.updated(), zone);
            ui.add(timeline, inboxItem(item, point, today), i == 0 ? 0 : 8);
        }
        if (shown < filtered.size()) {
            ui.add(timeline, ui.button("再显示 60 项", false, () -> {
                itemLimit += 60;
                renderTimeline();
            }), 8);
        }
    }

    private void renderDateStrip(List<Timeline.Day> days, LocalDate today) {
        if (dateScroll == null) return;
        if (dayFilter != null && days.stream().noneMatch(day -> day.date().equals(dayFilter))) dayFilter = null;
        allDates.setBackground(ui.shape(dayFilter == null ? Paper.SELECTED : Paper.SURFACE, Paper.BORDER, 11));
        int oldX = dateScroll.getScrollX();
        boolean changed = !days.equals(previousDays) || dateStrip.getChildCount() == 0;
        previousDays = days;
        dateStrip.removeAllViews();
        if (days.isEmpty()) {
            dateStrip.addView(ui.text("暂无事项日期", 12, Paper.MUTED, false));
            return;
        }
        for (Timeline.Day day : days) dateStrip.addView(dateNode(day, today), new LinearLayout.LayoutParams(ui.dp(78), ui.dp(63)));
        HorizontalScrollView view = dateScroll;
        int index = Timeline.nearest(days, dayFilter == null ? today : dayFilter);
        view.post(() -> {
            if (dateScroll == view) view.scrollTo(changed ? Math.max(0, ui.dp(78) * index + ui.dp(39) - view.getWidth() / 2) : oldX, 0);
        });
    }

    private View dateNode(Timeline.Day day, LocalDate today) {
        boolean selected = day.date().equals(dayFilter);
        String date = Timeline.label(day.date(), today);
        View marker = new View(this) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                float x = getWidth() / 2f;
                if (selected || isPressed() || isFocused()) {
                    paint.setColor(selected ? Paper.SELECTED : Paper.SIDEBAR);
                    canvas.drawRoundRect(ui.dp(3), ui.dp(2), getWidth() - ui.dp(3), getHeight() - ui.dp(2), ui.dp(9), ui.dp(9), paint);
                }
                paint.setColor(Paper.BORDER);
                paint.setStrokeWidth(ui.dp(1));
                canvas.drawLine(0, ui.dp(32), getWidth(), ui.dp(32), paint);
                paint.setColor(Paper.PEACH);
                canvas.drawCircle(x, ui.dp(32), ui.dp(selected ? 5 : 3), paint);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);
                paint.setColor(Paper.INK);
                canvas.drawText(date, x, ui.dp(21), paint);
                paint.setTextSize(11 * getResources().getDisplayMetrics().scaledDensity);
                paint.setColor(Paper.MUTED);
                canvas.drawText(day.count() + " 项", x, ui.dp(51), paint);
            }
        };
        marker.setContentDescription(date + "，" + day.count() + " 项");
        marker.setFocusable(true);
        marker.setSelected(selected);
        marker.setOnClickListener(view -> {
            dayFilter = day.date().equals(dayFilter) ? null : day.date();
            itemLimit = 60;
            renderTimeline();
        });
        return marker;
    }

    private HorizontalScrollView filters() {
        HorizontalScrollView wrapper = new HorizontalScrollView(this);
        wrapper.setHorizontalScrollBarEnabled(false);
        LinearLayout buttons = ui.row();
        addFilter(buttons, null, "全部");
        for (Intake.Kind kind : KINDS) addFilter(buttons, kind, kind.label);
        wrapper.addView(buttons);
        return wrapper;
    }

    private void addFilter(LinearLayout buttons, Intake.Kind selected, String title) {
        Button button = ui.button(title, category == selected, () -> {
            category = selected;
            itemLimit = 60;
            render(true);
        });
        button.setSelected(category == selected);
        if (buttons.getChildCount() == 0) buttons.addView(button);
        else ui.marginButton(buttons, button);
    }

    private View inboxItem(InboxStore.Entry item, Timeline.Point point, LocalDate today) {
        LinearLayout container = ui.row();
        container.setPadding(ui.dp(13), ui.dp(11), ui.dp(13), ui.dp(11));
        container.setMinimumHeight(ui.dp(74));
        container.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2096442b),
                ui.shape(item.changed() ? Paper.SELECTED : Paper.SURFACE, Paper.BORDER, 13), null));
        LinearLayout labels = ui.column();
        String status = item.done() ? " · 已处理" : item.attention() ? " · 待确认" : item.changed() ? " · 已改期" : "";
        ui.add(labels, ui.text(item.kind().label + (item.demo() ? " · 示例" : "") + status, 12, Paper.category(item.kind()), true), 0);
        TextView title = ui.text(item.title(), 16, Paper.INK, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        ui.add(labels, title, 3);
        var origins = new LinkedHashSet<String>();
        for (InboxStore.Evidence evidence : store.evidence(item.id())) origins.add(evidence.source().label);
        ui.add(labels, ui.text(String.join("  +  ", origins), 12, Paper.MUTED, false), 3);
        ui.weight(container, labels);
        String time = (dayFilter == null ? point.label(today) + "\n" : "") + point.basis() + " " + point.time();
        TextView date = ui.text(time, 12, point.deadline() ? Paper.MAROON : Paper.MUTED, true);
        date.setGravity(Gravity.END);
        date.setPadding(ui.dp(9), 0, 0, 0);
        container.addView(date, new LinearLayout.LayoutParams(ui.dp(80), -2));
        container.setFocusable(true);
        container.setOnClickListener(view -> {
            openedId = item.id();
            render(false);
        });
        return container;
    }

    private void detail(LinearLayout body, InboxStore.Entry entry) {
        ui.add(body, ui.text(entry.kind().label + (entry.demo() ? " · 示例" : ""), 13, Paper.category(entry.kind()), true), 0);
        ui.add(body, ui.text(entry.title(), 24, Paper.MAROON, true), 4);
        if (entry.due() != null) {
            ui.add(body, ui.text("截止  " + Reminders.date(entry.due()), 16, Paper.INK, true), 11);
            int hours = preferences.rule().reminderHours();
            if (hours > 0 && !entry.attention() && !entry.done()) {
                long reminderAt = entry.due() - hours * InboxStore.HOUR;
                String label = entry.demo() ? "示例提醒  " : "提醒时间  ";
                String time = Reminders.date(reminderAt);
                if (!entry.demo() && reminderAt <= System.currentTimeMillis()) time += " · 已到提醒窗口";
                ui.add(body, ui.text(label + time, 12, Paper.MUTED, false), 4);
            }
        } else if (entry.kind() == Intake.Kind.EVENT || entry.kind() == Intake.Kind.HOMEWORK) {
            ui.add(body, ui.text("截止时间待确认", 13, Paper.MUTED, false), 11);
        }
        if (entry.attention()) ui.add(body, ui.text("原消息的时间或对应事项待确认，请核对下方原文。", 13, Paper.MAROON, true), 6);

        if (entry.link() != null) {
            ui.add(body, ui.button(LinkRouter.actionLabel(entry) + "  ↗", true, () -> openLink(entry.link())), 11);
            ui.add(body, ui.text(android.net.Uri.parse(entry.link()).getHost(), 12, Paper.MUTED, false), 4);
        } else if (entry.kind() == Intake.Kind.HOMEWORK) {
            ui.add(body, ui.text("原消息里没有可用的提交链接。", 13, Paper.MUTED, false), 8);
        }
        if (entry.demo() && entry.kind() == Intake.Kind.HOMEWORK && !entry.changed() && entry.title().contains("多元函数")) {
            ui.add(body, ui.button("模拟收到延期", false, this::postDemoChange), 8);
        }

        List<InboxStore.Evidence> records = store.evidence(entry.id());
        ui.add(body, ui.text("来源原文 · " + records.size() + " 条", 16, Paper.MAROON, true), 17);
        for (InboxStore.Evidence evidence : records) {
            LinearLayout card = ui.panel(Paper.SIDEBAR);
            String origin = evidence.context().isEmpty() ? evidence.source().label : evidence.source().label + " · " + evidence.context();
            ui.add(card, ui.text(origin, 13, Paper.MAROON, true), 0);
            ui.add(card, ui.text(Reminders.date(evidence.timestamp()), 12, Paper.MUTED, false), 3);
            TextView quote = ui.text(evidence.body(), 14, Paper.INK, false);
            quote.setTextIsSelectable(true);
            ui.add(card, quote, 7);
            if (evidence.link() != null && !evidence.link().equals(entry.link())) {
                LinearLayout row = ui.row();
                row.addView(ui.button("打开这条来源的链接", false, () -> openLink(evidence.link())));
                ui.add(card, row, 5);
            }
            ui.add(body, card, 8);
        }
        LinearLayout actions = ui.row();
        ui.weight(actions, ui.button(entry.done() ? "恢复待处理" : "标记已处理", false, () -> {
            store.setDone(entry.id(), !entry.done());
            render(true);
        }));
        ui.marginButton(actions, ui.button("删除", false, () -> new AlertDialog.Builder(this).setTitle("删除这项信息？")
                .setMessage("这项信息及其来源原文会从本机移除。").setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    store.delete(entry.id());
                    openedId = -1;
                    render(false);
                }).show()));
        ui.add(body, actions, 14);
    }

    private void settings(LinearLayout body) {
        ui.add(body, ui.text("设置", 30, Paper.INK, true), 0);
        LinearLayout capture = ui.panel(Paper.SURFACE);
        ui.add(capture, ui.text("系统通知采集", 17, Paper.MAROON, true), 0);
        ui.add(capture, ui.text(preferences.capturing() && listenerGranted() ? captureStatus() :
                "等待授权。轻松汇只保存已选来源里识别到的事项，数据留在本机。", 13, Paper.MUTED, false), 4);
        LinearLayout captureButtons = ui.row();
        captureButtons.addView(ui.button(preferences.capturing() && listenerGranted() ? "暂停采集" : "开启采集", false, () -> {
            if (preferences.capturing() && listenerGranted()) {
                preferences.setCapturing(false);
                render(true);
            } else enableCapture();
        }));
        ui.marginButton(captureButtons, ui.button("系统授权", false, this::openCaptureSettings));
        ui.add(capture, captureButtons, 8);
        ui.add(body, capture, 11);

        LinearLayout course = ui.panel(Paper.SURFACE);
        ui.add(course, ui.text("课程平台", 17, Paper.INK, true), 0);
        var platforms = ui.row();
        platforms.addView(ui.button("学习通", false, () -> openLink(CourseLinks.CHAOXING)));
        ui.marginButton(platforms, ui.button("国科大在线", false, () -> openLink(CourseLinks.UCAS)));
        ui.add(course, platforms, 8);
        ui.add(body, course, 10);

        LinearLayout rules = ui.panel(Paper.SURFACE);
        ui.add(rules, ui.text("订阅与提醒", 17, Paper.MAROON, true), 0);
        ui.add(rules, ui.text(ruleSummary(preferences.rule()), 13, Paper.MUTED, false), 4);
        var ruleActions = ui.row();
        ruleActions.addView(ui.button("生成订阅", true, this::instructionDialog));
        ui.marginButton(ruleActions, ui.button("编辑规则", false, this::editRule));
        ui.add(rules, ruleActions, 7);
        ui.add(rules, ui.button(Reminders.enabled(this) ? "管理轻松汇的提醒通知" : "允许轻松汇发送提醒", false, this::requestReminderPermission), 5);
        ui.add(body, rules, 10);

        LinearLayout provider = ui.panel(Paper.SURFACE);
        ModelClient.Configuration config = model.configuration();
        ui.add(provider, ui.text("订阅模型", 17, Paper.MAROON, true), 0);
        ui.add(provider, ui.text(config.url().isEmpty() ? "连接兼容模型后可生成订阅并学习作业通知样式。" :
                config.model() + " · 已保存 " + preferences.homeworkPatterns().mappings().size() + " 条作业规则", 13, Paper.MUTED, false), 4);
        ui.add(provider, ui.button("配置兼容模型", false, this::configureModel), 7);
        ui.add(body, provider, 10);

        LinearLayout samples = ui.panel(Paper.SIDEBAR);
        ui.add(samples, ui.text("示例数据", 17, Paper.MAROON, true), 0);
        LinearLayout controls = ui.row();
        controls.addView(ui.button("体验示例", false, this::loadDemo));
        ui.marginButton(controls, ui.button("清除示例", false, () -> {
            store.deleteDemo();
            toast("示例已清除");
        }));
        ui.add(samples, controls, 5);
        ui.add(body, samples, 10);
        ui.add(body, ui.text("轻松汇 · Android 0.2.2", 12, Paper.MUTED, false), 14);
    }

    private void learnHomework() {
        if (learning || System.currentTimeMillis() < learnAfter || model.configuration().url().isEmpty()) return;
        var corpus = store.homeworkCorpus();
        if (!corpus.usable() || preferences.homeworkPatterns().fingerprint().equals(corpus.fingerprint())) return;
        learning = true;
        executor.execute(() -> {
            try { preferences.saveHomeworkPatterns(model.learnHomework(corpus)); }
            catch (Exception unavailable) { System.err.println("Homework patterns unavailable: " + unavailable.getClass().getSimpleName()); }
            finally { main.post(() -> { learning = false; learnAfter = System.currentTimeMillis() + 10 * 60_000; }); }
        });
    }

    private CharSequence captureStatus() {
        long received = preferences.lastCapture();
        String status = received == 0 ? "通知采集已授权 · 等待匹配的新通知" : "最近一次收录  " + Reminders.date(received);
        SpannableString indicator = new SpannableString("●  " + status);
        indicator.setSpan(new ForegroundColorSpan(Paper.GREEN), 0, 1, 0);
        return indicator;
    }

    private boolean listenerGranted() {
        ComponentName listener = new ComponentName(this, NotificationCapture.class);
        if (Build.VERSION.SDK_INT >= 27) {
            return getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(listener);
        }
        String enabled = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (enabled == null) return false;
        for (String component : enabled.split(":")) {
            if (listener.equals(ComponentName.unflattenFromString(component))) return true;
        }
        return false;
    }

    private void enableCapture() {
        preferences.setCapturing(true);
        if (!listenerGranted()) openCaptureSettings();
        else render(true);
    }

    private void openCaptureSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (android.content.ActivityNotFoundException unavailable) {
            toast("请在系统设置中搜索“通知使用权”。");
        }
    }

    private void requestReminderPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 42);
        } else {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == 42) {
            Reminders.schedule(this);
            render(true);
        }
    }

    private void openLink(String link) {
        if (!LinkRouter.open(this, link)) toast("这台设备没有可打开该链接的应用。");
    }

    private void instructionDialog() {
        LinearLayout content = dialogContent();
        EditText input = field("例如：只收微信的报名通知，截止前两天提醒我", "", 3);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1_000)});
        ui.add(content, input, 0);
        boolean modelConfigured = !model.configuration().url().isEmpty();
        String hint = !modelConfigured ? "本地生成适合常用来源、类型和提醒设置。" :
                "使用模型时，只发送这段要求和当前订阅规则。";
        ui.add(content, ui.text(hint, 12, Paper.MUTED, false), 6);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("你想跟进哪些信息？").setView(content)
                .setNegativeButton("取消", null).setPositiveButton("本地生成", null);
        if (modelConfigured) builder.setNeutralButton("用模型生成", null);
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                String phrase = input.getText().toString();
                Intake.Rule proposal = Intake.interpret(phrase, preferences.rule());
                dialog.dismiss();
                confirmRule(proposal);
            } catch (IllegalArgumentException error) {
                input.setError(error.getMessage());
            }
        });
        if (modelConfigured) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                String instruction = input.getText().toString().trim();
                if (instruction.isEmpty() || instruction.length() > 1_000) {
                    input.setError("请输入 1 至 1000 字的订阅要求。");
                    return;
                }
                Intake.Rule current = preferences.rule();
                Button remote = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
                Button local = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                remote.setEnabled(false);
                local.setEnabled(false);
                remote.setText("正在生成");
                executor.execute(() -> {
                    try {
                        Intake.Rule proposal = model.draft(instruction, current);
                        runOnUiThread(() -> {
                            if (isDestroyed() || !dialog.isShowing()) return;
                            dialog.dismiss();
                            confirmRule(proposal);
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> {
                            if (isDestroyed() || !dialog.isShowing()) return;
                            remote.setEnabled(true);
                            local.setEnabled(true);
                            remote.setText("用模型生成");
                            String reason = error instanceof IllegalStateException ? error.getMessage() : "模型连接失败或返回格式无效。";
                            input.setError(reason + " 可以使用本地生成。");
                        });
                    }
                });
            });
        }
    }

    private void confirmRule(Intake.Rule proposal) {
        new AlertDialog.Builder(this).setTitle("确认订阅草案").setMessage(ruleSummary(proposal))
                .setNegativeButton("取消", null).setPositiveButton("启用订阅", (dialog, which) -> applyRule(proposal)).show();
    }

    private void applyRule(Intake.Rule proposal) {
        preferences.saveRule(proposal);
        Reminders.schedule(this);
        render(true);
        toast("订阅规则已更新");
    }

    private void editRule() {
        Intake.Rule current = preferences.rule();
        LinearLayout content = dialogContent();
        ui.add(content, ui.text("自动采集来源", 13, Paper.MAROON, true), 0);
        List<CheckBox> sourceChecks = new ArrayList<>();
        for (Intake.Source source : Intake.Source.values()) {
            if (source == Intake.Source.IMPORT) continue;
            CheckBox check = check(source.label, current.sources().contains(source));
            sourceChecks.add(check);
            ui.add(content, check, 1);
        }
        ui.add(content, ui.text("自动收录类型", 13, Paper.MAROON, true), 8);
        List<CheckBox> kindChecks = new ArrayList<>();
        for (Intake.Kind kind : KINDS) {
            if (kind == Intake.Kind.OTHER) continue;
            CheckBox check = check(kind.label, current.kinds().contains(kind));
            kindChecks.add(check);
            ui.add(content, check, 1);
        }
        EditText hours = field("提前小时数，0 表示关闭", Integer.toString(current.reminderHours()), 1);
        hours.setInputType(InputType.TYPE_CLASS_NUMBER);
        ui.add(content, ui.text("截止提醒 · 提前小时数", 13, Paper.MAROON, true), 8);
        ui.add(content, hours, 0);
        ui.add(content, ui.text("关键词 · 任一匹配；留空表示不限", 13, Paper.MAROON, true), 8);
        EditText keywords = field("例如：高数、项目协作", String.join("、", current.keywords()), 1);
        ui.add(content, keywords, 0);
        CheckBox changed = check("确认改期后提醒", current.notifyChanges());
        ui.add(content, changed, 3);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("编辑订阅").setView(scrollDialog(content))
                .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int offset;
            try {
                offset = Integer.parseInt(hours.getText().toString());
                if (offset < 0 || offset > 168) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                hours.setError("输入 0 到 168 小时。");
                return;
            }
            EnumSet<Intake.Source> sources = EnumSet.of(Intake.Source.IMPORT);
            EnumSet<Intake.Kind> kinds = EnumSet.noneOf(Intake.Kind.class);
            for (int i = 0; i < sourceChecks.size(); i++) if (sourceChecks.get(i).isChecked()) sources.add(Intake.Source.values()[i]);
            for (int i = 0; i < kindChecks.size(); i++) if (kindChecks.get(i).isChecked()) kinds.add(KINDS[i]);
            if (kinds.isEmpty()) {
                toast("请至少选择一个收录类型。");
                return;
            }
            try {
                var filter = Intake.keywords(keywords.getText().toString());
                dialog.dismiss();
                applyRule(new Intake.Rule(sources, kinds, offset, changed.isChecked(), filter));
            } catch (IllegalArgumentException invalid) {
                keywords.setError(invalid.getMessage());
            }
        });
    }

    private void configureModel() {
        ModelClient.Configuration config = model.configuration();
        LinearLayout content = dialogContent();
        EditText url = field("HTTPS 地址，例如 https://服务商域名/v1", config.url(), 1);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText name = field("模型名称", config.model(), 1);
        EditText key = field(model.hasKey() ? "API Key 已保存；留空保留" : "API Key（如服务端需要）", "", 1);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        ui.add(content, url, 0);
        ui.add(content, name, 5);
        ui.add(content, key, 5);
        ui.add(content, ui.text("支持 Chat Completions 接口。更换接口地址时请重新填写 API Key。", 12, Paper.MUTED, false), 6);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("配置模型").setView(content).setNegativeButton("取消", null)
                .setNeutralButton("清除配置", (popup, which) -> {
                    model.clear();
                    render(true);
                }).setPositiveButton("保存", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                model.configure(url.getText().toString(), name.getText().toString(), key.getText().toString());
                dialog.dismiss();
                render(true);
                toast("模型配置已保存");
            } catch (Exception invalid) {
                url.setError(invalid instanceof IllegalArgumentException ? invalid.getMessage() : "无法保存 API Key。");
            }
        });
    }

    private void importDialog(String shared, String subject) {
        if (isFinishing()) return;
        LinearLayout content = dialogContent();
        EditText raw = field("粘贴消息、公告或 HTTPS 链接", shared.length() > 12_000 ? shared.substring(0, 12_000) : shared, 4);
        EditText origin = field("来源标题（选填）", subject == null ? "" : subject, 1);
        Spinner categoryPicker = new Spinner(this);
        String[] names = {"自动识别", "作业", "报名", "资料", "待归类"};
        var adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names);
        categoryPicker.setAdapter(adapter);
        categoryPicker.setContentDescription("事项类型");
        ui.add(content, raw, 0);
        ui.add(content, origin, 5);
        ui.add(content, categoryPicker, 5);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("导入信息").setView(scrollDialog(content))
                .setNegativeButton("取消", null).setPositiveButton("收录", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String text = raw.getText().toString().trim();
            if (text.isEmpty()) {
                raw.setError("先填写一段文字或链接。");
                return;
            }
            int position = categoryPicker.getSelectedItemPosition();
            Intake.Kind chosen = position <= 0 ? null : KINDS[position - 1];
            InboxStore.Result result = store.capture(Intake.Source.IMPORT, origin.getText().toString(), text,
                    System.currentTimeMillis(), chosen, false);
            if (result.id() >= 0) {
                settingsOpen = false;
                openedId = result.id();
                dialog.dismiss();
                render(false);
            }
        });
    }

    private void loadDemo() {
        if (store.all().stream().noneMatch(InboxStore.Entry::demo)) addDemoItems();
        category = null;
        openedId = -1;
        settingsOpen = false;
        render(false);
    }

    private void addDemoItems() {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        long now = System.currentTimeMillis();
        String deadline = SAMPLE_DATE.format(today.plusDays(2));
        store.capture(Intake.Source.QQ, "高数班群", "【高数】第 6 次作业 多元函数微分，" + deadline + "晚上10点前提交到学习通。", now - 30_000, null, true);
        store.capture(Intake.Source.CHAOXING, "高等数学", "【高等数学】作业 06 多元函数微分，" + deadline +
                " 22:00 截止。课程入口 https://i.chaoxing.com/", now - 20_000, null, true);
        String event = "开源工具工作坊报名，" + SAMPLE_DATE.format(today.plusDays(4)) + " 18:00 截止。";
        store.capture(Intake.Source.WECHAT, "开发者社团", event, now - 11_000, null, true);
        store.capture(Intake.Source.IMPORT, "活动公告示例", event, now - 10_000, null, true);
        store.capture(Intake.Source.IMPORT, "项目文档示例", "Git 分支协作指南 https://git-scm.com/book/zh/v2", now, null, true);
    }

    private void postDemoChange() {
        String newDeadline = SAMPLE_DATE.format(LocalDate.now().plusDays(5));
        store.capture(Intake.Source.QQ, "高数班群", "【高数】第 6 次作业延期到 " + newDeadline + "晚上10点。", System.currentTimeMillis(), null, true);
        render(true);
    }

    private LinearLayout dialogContent() {
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(22), ui.dp(9), ui.dp(22), ui.dp(6));
        return content;
    }

    private ScrollView scrollDialog(View body) {
        ScrollView wrapper = new ScrollView(this);
        wrapper.addView(body);
        return wrapper;
    }

    private EditText field(String hint, String initial, int lines) {
        EditText input = new EditText(this);
        input.setTextColor(Paper.INK);
        input.setHintTextColor(Paper.MUTED);
        input.setTextSize(15);
        input.setHint(hint);
        input.setText(initial);
        input.setSingleLine(lines == 1);
        if (lines > 1) {
            input.setMinLines(lines);
            input.setGravity(Gravity.TOP | Gravity.START);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        }
        return input;
    }

    private CheckBox check(String label, boolean selected) {
        CheckBox check = new CheckBox(this);
        check.setText(label);
        check.setChecked(selected);
        check.setMinHeight(ui.dp(44));
        return check;
    }

    private String ruleSummary(Intake.Rule rule) {
        var sources = new ArrayList<String>();
        var kinds = new ArrayList<String>();
        for (Intake.Source source : rule.sources()) if (source != Intake.Source.IMPORT) sources.add(source.label);
        for (Intake.Kind kind : rule.kinds()) if (kind != Intake.Kind.OTHER) kinds.add(kind.label);
        String timing = rule.reminderHours() == 0 ? "截止提醒已关闭" : "提前 " + rule.reminderHours() + " 小时提醒";
        return (sources.isEmpty() ? "仅手动导入" : String.join("、", sources)) + " · " +
                (kinds.isEmpty() ? "无自动收录类型" : String.join("、", kinds)) + " · " + timing
                + (rule.notifyChanges() ? " · 改期提醒" : "")
                + (rule.keywords().isEmpty() ? "" : "\n关键词  " + String.join("、", rule.keywords()));
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
