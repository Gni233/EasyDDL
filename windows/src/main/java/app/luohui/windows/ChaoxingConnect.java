package app.luohui.windows;

import app.luohui.core.CourseLinks;
import app.luohui.core.Intake.Kind;
import app.luohui.windows.DesktopInbox.Channel;
import app.luohui.windows.DesktopInbox.CourseWork;
import app.luohui.windows.DesktopInbox.Input;
import app.luohui.windows.DesktopInbox.WorkDetail;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class ChaoxingConnect {
    static final String HOME = "https://i.chaoxing.com/";
    static final String UCAS_COURSES = "https://mooc.ucas.edu.cn/courselist/mycourse";
    private static final List<String> COURSE_FIELDS = List.of("courseId", "clazzId", "classId");
    private static final List<String> WORK_FIELDS = List.of("workId", "answerId", "workAnswerId", "workRelationId", "homeworkId");
    private static final List<String> OPEN_STATES = List.of("未交", "未提交", "未完成", "待提交", "待作答", "待完成", "去作答",
            "继续作答", "可补交", "补交", "未作答", "待重做");

    record Scan(List<Input> inputs, Set<String> completed, List<String> courses, int inspected, int skipped, boolean partial) {}

    private Process process;
    private final Map<String, Process> workWindows = new LinkedHashMap<>();

    synchronized boolean running() { return process != null && process.isAlive(); }

    synchronized boolean open(Path directory, String url, Consumer<Scan> completed, Consumer<String> status) throws IOException {
        if (running()) return false;
        Process current = WindowsBridge.start("chaoxing", Long.toString(ProcessHandle.current().pid()),
                directory.resolve("chaoxing-webview").toString(), url);
        process = current;
        Thread.ofVirtual().name("luohui-chaoxing").start(() -> read(current, completed, status));
        return true;
    }

    synchronized void stop() {
        if (process != null) closeInput(process);
        process = null;
        workWindows.values().forEach(ChaoxingConnect::closeInput);
        workWindows.clear();
    }

    synchronized boolean openAssignment(Path directory, String link, Consumer<WorkDetail> details, Consumer<String> status) throws IOException {
        Route route = route(link, true);
        if (route == null) throw new IOException("作业入口无法识别。");
        Process existing = workWindows.get(route.href);
        if (existing != null && existing.isAlive()) return false;
        Process workWindow = WindowsBridge.start("assignment", directory.resolve("chaoxing-webview").toString(), route.href);
        workWindows.put(route.href, workWindow);
        Thread.ofVirtual().name("luohui-assignment").start(() -> readAssignment(route.href, workWindow, details, status));
        return true;
    }

    private void readAssignment(String link, Process workWindow, Consumer<WorkDetail> details, Consumer<String> status) {
        try (var reader = new BufferedReader(new InputStreamReader(workWindow.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.equals("WORK_READY")) status.accept("已在轻松汇内打开作答窗口。");
                else if (line.equals("WORK_STALE")) status.accept("作业入口需要更新。请同步课程作业后再打开。");
                else if (line.equals("WORK_ERROR")) status.accept("作答窗口启动失败，可以重新打开。");
                else if (line.startsWith("WORK_DETAIL\t") && line.length() < 150_000) {
                    JSONObject detail = new JSONObject(decode(line.substring(12)));
                    details.accept(new WorkDetail(multiline(detail, "overview", 3000), multiline(detail, "prompts", 18_000),
                            multiline(detail, "attachments", 3000)));
                }
            }
        } catch (IOException | IllegalArgumentException | org.json.JSONException unavailable) {
            status.accept("作业详情读取中断，可以重新打开。");
        } finally {
            closeInput(workWindow);
            synchronized (this) { workWindows.remove(link, workWindow); }
        }
    }

    private void read(Process current, Consumer<Scan> completed, Consumer<String> status) {
        ArrayList<JSONObject> pages = new ArrayList<>();
        boolean started = false;
        try (var reader = new BufferedReader(new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.equals("CHAO_READY")) {
                    started = true;
                } else if (line.equals("CHAO_ERROR")) {
                    started = true;
                    status.accept("学习通网页组件启动失败。");
                } else if (line.equals("CHAO_LOGIN")) {
                    status.accept("请在课程平台窗口内完成官方登录。");
                } else if (line.equals("CHAO_NAVIGATION_ERROR")) {
                    status.accept("学习通网页加载失败，可以在网页窗口刷新。");
                } else if (line.equals("CHAO_CATALOG_UNKNOWN")) {
                    status.accept("课程平台 · 未确认课程列表，可以重新同步。");
                } else if (line.equals("CHAO_EMPTY_CATALOG")) {
                    status.accept("当前课程平台显示暂无课程。");
                } else if (line.startsWith("CHAO_COVERAGE\t") && line.length() < 1_000) {
                    status.accept(decode(line.substring(14)));
                } else if (line.startsWith("CHAO_PAGE\t") && pages.size() < 25 && line.length() < 1_000_000) {
                    pages.add(new JSONObject(decode(line.substring(10))));
                } else if (line.startsWith("CHAO_DONE\t")) {
                    completed.accept(scan(pages, line.startsWith("CHAO_DONE\t1"), System.currentTimeMillis()));
                    pages.clear();
                }
            }
            if (!started) status.accept("无法打开学习通网页组件。");
        } catch (IOException | IllegalArgumentException | org.json.JSONException problem) {
            status.accept("学习通同步中断，可以重试。");
        } finally {
            closeInput(current);
            synchronized (this) {
                if (process == current) process = null;
            }
        }
    }

    private static void closeInput(Process current) {
        try {
            current.getOutputStream().close();
        } catch (IOException ignored) {
            // The companion also closes its window if the parent process exits.
        }
    }

    static Scan scan(List<JSONObject> pages, boolean partial, long now) {
        Map<String, Input> inputs = new LinkedHashMap<>();
        Set<String> completed = new LinkedHashSet<>();
        List<String> courses = new ArrayList<>();
        int inspected = 0;
        int skipped = 0;
        for (JSONObject page : pages) {
            Route list = route(page.optString("page"), false);
            if (list == null) { partial = true; continue; }
            String course = field(page, "course", 160);
            String scope = list.courseScope();
            if (course.isEmpty() && !scope.isEmpty()) course = "课程 " + scope.replace('/', '·');
            if (!course.isEmpty() && !courses.contains(course)) courses.add(course);
            inspected += Math.clamp(page.optInt("inspected"), 0, 2_000);
            skipped += Math.clamp(page.optInt("skipped"), 0, 2_000);
            partial |= page.optBoolean("more") || page.optInt("inspected") == 0 && !page.optBoolean("empty");
            var finished = page.optJSONArray("completed");
            if (finished != null) for (int i = 0; i < Math.min(300, finished.length()); i++) {
                String key = CourseLinks.assignmentKey(assignmentAddress(finished.optString(i)));
                if (key != null) completed.add(key);
            }
            var rows = page.optJSONArray("rows");
            if (rows == null) { partial = true; continue; }
            for (int i = 0; i < Math.min(300, rows.length()); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) { skipped++; continue; }
                String title = field(row, "title", 160);
                String state = field(row, "status", 20);
                Route work = route(row.optString("url"), true);
                if (title.isEmpty() || !OPEN_STATES.contains(state) || work == null && scope.isEmpty() && course.isEmpty()) {
                    skipped++;
                    continue;
                }
                String oldIdentity = "chaoxing:course:" + list.host + '\n' + (scope.isEmpty() ? course : scope) + '\n' + title;
                String identity = work == null ? oldIdentity : "chaoxing:work:" + work.href;
                String date = field(row, "deadline", 45).replace('T', ' ').replace('：', ':');
                String origin = course.isEmpty() ? "学习通作业页" : course;
                String timeText = field(row, "timeText", 80);
                String body = (course.isEmpty() ? "" : "【" + course + "】") + title + '\n' + state
                        + (date.isEmpty() ? "" : "\n截止时间 " + date) + (work == null ? "" : "\n" + work.href);
                var detail = new CourseWork(identity, oldIdentity, title, state, date, work == null ? null : work.href);
                String evidence = timeText.isEmpty() || !date.isEmpty() ? body : body + "\n" + timeText + "（抓取时）";
                inputs.put(identity, new Input(Channel.CHAOXING, origin, evidence, now, Kind.HOMEWORK, false,
                        identity + '\n' + body, detail));
            }
        }
        for (Input pending : inputs.values()) completed.remove(CourseLinks.assignmentKey(pending.courseWork().link()));
        return new Scan(List.copyOf(inputs.values()), Set.copyOf(completed), List.copyOf(courses), inspected, skipped, partial || skipped > 0);
    }

    static boolean assignmentLink(String input) { return input != null && route(input, true) != null; }

    static String assignmentAddress(String input) {
        Route assignment = input == null ? null : route(input, true);
        return assignment == null ? null : assignment.href;
    }

    private static Route route(String input, boolean assignment) {
        if (input.length() > 2048) return null;
        try {
            URI uri = URI.create(input);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getPort() != -1 && uri.getPort() != 443) return null;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (!host.equals("chaoxing.com") && !host.endsWith(".chaoxing.com") && !host.equals("mooc.ucas.edu.cn")
                    && !host.equals("mooc.mooc.ucas.edu.cn")
                    || host.startsWith("passport") || host.startsWith("sso.") || host.startsWith("cas.")) return null;
            String path = uri.getRawPath();
            String lowerPath = path.toLowerCase(Locale.ROOT);
            if (lowerPath.matches(".*(?:login|signin|captcha|passport).*")) return null;
            if (assignment && !lowerPath.matches(".*?/(?:work|homework)/(?:task|dowork|dohomework(?:new)?|detail|answer|read|view)/?")) return null;
            Map<String, String> identifiers = new LinkedHashMap<>();
            String query = uri.getRawQuery();
            if (query != null) {
                for (String entry : query.split("&")) {
                    String[] parameter = entry.split("=", 2);
                    if (parameter.length == 2 && parameter[1].matches("[A-Za-z0-9_-]{1,100}")) {
                        identifiers.putIfAbsent(parameter[0], parameter[1]);
                    }
                }
            }
            if (assignment && WORK_FIELDS.stream().noneMatch(identifiers::containsKey)) return null;
            var values = new ArrayList<String>();
            var identifiersForCourse = new ArrayList<String>();
            for (String name : COURSE_FIELDS) {
                if (!identifiers.containsKey(name)) continue;
                values.add(name + "=" + identifiers.get(name));
                identifiersForCourse.add(identifiers.get(name));
            }
            if (assignment && identifiers.containsKey("cpi")) values.add("cpi=" + identifiers.get("cpi"));
            if (assignment) for (String name : WORK_FIELDS) {
                if (identifiers.containsKey(name)) values.add(name + "=" + identifiers.get(name));
            }
            return new Route(host, "https://" + host + path + (values.isEmpty() ? "" : "?" + String.join("&", values)),
                    String.join("/", identifiersForCourse));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private record Route(String host, String href, String courseScope) {}

    private static String decode(String field) {
        return new String(Base64.getDecoder().decode(field), StandardCharsets.UTF_8);
    }

    private static String field(JSONObject source, String key, int limit) {
        String value = source.optString(key).replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", " ").strip();
        return value.length() > limit ? value.substring(0, limit) : value;
    }

    private static String multiline(JSONObject source, String key, int limit) {
        String value = source.optString(key).replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", " ").strip();
        return value.length() > limit ? value.substring(0, limit) : value;
    }
}
