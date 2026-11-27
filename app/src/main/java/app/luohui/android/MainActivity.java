package app.luohui.android;

import app.luohui.core.Intake;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.InputFilter;
import android.text.TextUtils;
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
    private Intake.Kind category;
    private long openedId = -1;
    private boolean settingsOpen;
    private int itemLimit = 60;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = () -> {
        if (!isDestroyed() && !isFinishing()) render(true);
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
    }

    @Override protected void onResume() {
        super.onResume();
        render(true);
        Reminders.schedule(this);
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
        int oldY = keepScroll && scroll != null ? scroll.getScrollY() : 0;
        root.removeAllViews();

        LinearLayout masthead = ui.row();
        masthead.setPadding(ui.dp(18), ui.dp(7), ui.dp(18), ui.dp(6));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_luohui);
        masthead.addView(logo, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));
        TextView brand = ui.text("罗汇", 20, Paper.INK, true);
        brand.setPadding(ui.dp(9), 0, 0, 0);
        ui.weight(masthead, brand);
        if (settingsOpen || openedId >= 0) ui.marginButton(masthead, ui.button("返回收件箱", false, this::onBackPressed));
        else ui.marginButton(masthead, ui.button("设置", false, () -> {
            settingsOpen = true;
            render(false);
        }));
        ui.add(root, masthead, 0);
        ui.line(root, 0);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        LinearLayout contents = ui.column();
        contents.setPadding(ui.dp(18), ui.dp(15), ui.dp(18), ui.dp(26));
        scroll.addView(contents, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        InboxStore.Entry entry = openedId >= 0 ? store.find(openedId) : null;
        if (settingsOpen) settings(contents);
        else if (entry != null) detail(contents, entry);
        else {
            openedId = -1;
            inbox(contents);
        }
        ScrollView target = scroll;
        if (oldY > 0) target.post(() -> target.scrollTo(0, oldY));
    }

    private void inbox(LinearLayout body) {
        LinearLayout heading = ui.row();
        ui.weight(heading, ui.text("聚合收件箱", 28, Paper.PEACH, true));
        ui.marginButton(heading, ui.button("＋ 导入", true, () -> importDialog("", "")));
        ui.add(body, heading, 0);

        LinearLayout subscription = ui.panel(Paper.PANEL);
        ui.add(subscription, ui.text("当前订阅", 13, Paper.MAROON, true), 0);
        ui.add(subscription, ui.text(ruleSummary(preferences.rule()), 13, Paper.INK, false), 4);
        LinearLayout tools = ui.row();
        tools.addView(ui.button("说一句，生成订阅", false, this::instructionDialog));
        ui.add(subscription, tools, 7);
        ui.add(body, subscription, 13);

        boolean active = preferences.capturing() && listenerGranted();
        LinearLayout capture = ui.row();
        ui.weight(capture, ui.text(active ? captureStatus() : "通知采集未开启", 12, Paper.MUTED, false));
        if (!active) ui.marginButton(capture, ui.button("开启采集", false, this::enableCapture));
        ui.add(body, capture, 8);
        ui.add(body, filters(), 4);
        ui.line(body, 4);

        List<InboxStore.Entry> items = store.all();
        List<InboxStore.Entry> filtered = new ArrayList<>();
        for (InboxStore.Entry item : items) {
            if (category == null || category == item.kind()) filtered.add(item);
        }
        if (filtered.isEmpty()) {
            LinearLayout empty = ui.panel(Paper.SIDEBAR);
            ui.add(empty, ui.text(items.isEmpty() ? "还没有收录的事项" : "这个类型暂无事项", 17, Paper.MAROON, true), 0);
            if (items.isEmpty()) {
                ui.add(empty, ui.text("开启系统通知采集，或从其他应用分享文字和链接到罗汇。", 13, Paper.MUTED, false), 4);
                LinearLayout controls = ui.row();
                controls.addView(ui.button("体验示例", false, this::loadDemo));
                ui.add(empty, controls, 8);
            }
            ui.add(body, empty, 13);
            return;
        }
        ui.add(body, ui.text(filtered.size() + " 项", 12, Paper.MUTED, false), 12);
        int shown = Math.min(itemLimit, filtered.size());
        for (int i = 0; i < shown; i++) ui.add(body, inboxItem(filtered.get(i)), 7);
        if (shown < filtered.size()) {
            ui.add(body, ui.button("再显示 60 项", false, () -> {
                itemLimit += 60;
                render(true);
            }), 8);
        }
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

    private View inboxItem(InboxStore.Entry item) {
        LinearLayout container = ui.row();
        container.setPadding(ui.dp(13), ui.dp(11), ui.dp(13), ui.dp(11));
        container.setMinimumHeight(ui.dp(74));
        container.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2096442b),
                ui.shape(item.changed() ? Paper.SELECTED : Paper.SIDEBAR, Paper.BORDER, 12), null));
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
        if (item.due() != null) {
            TextView date = ui.text(Reminders.date(item.due()), 12, Paper.MAROON, true);
            date.setGravity(Gravity.END);
            date.setPadding(ui.dp(9), 0, 0, 0);
            container.addView(date, new LinearLayout.LayoutParams(ui.dp(104), -2));
        }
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
        ui.add(body, ui.text("设置", 28, Paper.PEACH, true), 0);
        LinearLayout capture = ui.panel(Paper.PANEL);
        ui.add(capture, ui.text("系统通知采集", 17, Paper.MAROON, true), 0);
        ui.add(capture, ui.text(preferences.capturing() && listenerGranted() ? captureStatus() :
                "等待授权。罗汇只保存已选来源里识别到的事项，数据留在本机。", 13, Paper.MUTED, false), 4);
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

        LinearLayout rules = ui.panel(Paper.SIDEBAR);
        ui.add(rules, ui.text("订阅与提醒", 17, Paper.MAROON, true), 0);
        ui.add(rules, ui.text(ruleSummary(preferences.rule()), 13, Paper.MUTED, false), 4);
        ui.add(rules, ui.button("手动编辑订阅", false, this::editRule), 7);
        ui.add(rules, ui.button(Reminders.enabled(this) ? "管理罗汇的提醒通知" : "允许罗汇发送提醒", false, this::requestReminderPermission), 5);
        ui.add(body, rules, 10);

        LinearLayout provider = ui.panel(Paper.SIDEBAR);
        ModelClient.Configuration config = model.configuration();
        ui.add(provider, ui.text("订阅模型", 17, Paper.MAROON, true), 0);
        ui.add(provider, ui.text(config.url().isEmpty() ? "可选。发送给模型的只有你输入的订阅要求和当前规则。" :
                "当前模型  " + config.model(), 13, Paper.MUTED, false), 4);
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
        ui.add(body, ui.text("罗汇 0.1.0", 12, Paper.MUTED, false), 14);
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
