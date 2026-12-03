package app.luohui.windows;

import app.luohui.core.CourseProgress;
import app.luohui.windows.ChaoxingConnect.Provider;
import app.luohui.windows.ChaoxingConnect.Report;
import app.luohui.windows.ChaoxingConnect.State;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

public final class CourseCoverageCases {
    private static final Provider PROVIDER = Provider.UCAS;
    private static final String ORIGINAL = "original course intake";
    private static final String CHANGED = "new course intake";

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("course-coverage-");
        long start = System.currentTimeMillis() - 10_000;
        var store = new CourseSync(directory);
        var partial = new Report(PROVIDER, "本学期", 1, 8, false, List.of("程序设计"));
        store.record(partial, ORIGINAL, start);
        var initial = store.snapshot(PROVIDER);
        require(initial.completion() == null && !initial.recentlyComplete(ORIGINAL, start)
                && initial.coverage(CourseProgress.hash(ORIGINAL)).contains("本次核对 1 / 8 门"),
                "a first partial check provides progress and no complete-coverage timestamp");

        var full = new Report(PROVIDER, "本学期", 8, 8, false, List.of());
        store.record(full, ORIGINAL, start + 1);
        var complete = store.snapshot(PROVIDER).completion();
        require(complete.at() == start + 1 && complete.total() == 8
                && store.snapshot(PROVIDER).recentlyComplete(ORIGINAL, start + 1)
                && !store.snapshot(PROVIDER).recentlyComplete(CHANGED, start + 1)
                && !store.snapshot(PROVIDER).recentlyComplete(ORIGINAL, start + 30_002),
                "only a recent complete check of the same scope satisfies the manual check shortcut");

        store.record(partial, ORIGINAL, start + 2);
        var same = new CourseSync(directory).snapshot(PROVIDER);
        require(same.completion().equals(complete) && same.lastAttemptAt() == start + 2
                && !same.recentlyComplete(ORIGINAL, start + 2)
                && same.coverage(CourseProgress.hash(ORIGINAL)).contains("上次完整核对 8 / 8 门"),
                "a newer partial check preserves the earlier full result and prevents skipping the check");

        store.record(new Report(PROVIDER, "本学期", 3, 3, false, List.of("实验课")), CHANGED, start + 3);
        store.failed(PROVIDER, State.TIMEOUT, CHANGED, start + 4);
        var other = new CourseSync(directory).snapshot(PROVIDER);
        String changed = other.coverage(CourseProgress.hash(CHANGED));
        require(other.report().partial() && other.completion().equals(complete) && other.lastAttemptAt() == start + 4
                && changed.contains("上次核对 3 / 3 门") && changed.contains("先前范围完整核对 8 / 8 门")
                && changed.contains("待核对 · 实验课"), "listed gaps and scopes survive failures and restarts");

        store.failed(PROVIDER, State.LOGIN, CHANGED, start + 5);
        store.connected(PROVIDER, CHANGED, start + 6);
        var reconnected = new CourseSync(directory).snapshot(PROVIDER);
        require(reconnected.completion().equals(complete) && !reconnected.recentlyComplete(CHANGED, start + 6),
                "reconnecting preserves recorded coverage and does not complete a check");

        verifyLegacy(directory, full, partial, start + 7);
        System.out.println("PASS Windows retains complete scoped coverage across partial, failed, legacy and reconnected course checks");
    }

    private static void verifyLegacy(Path directory, Report full, Report partial, long now) throws Exception {
        var path = directory.resolve("course-sync-ucas.properties");
        new CourseSync(directory).record(full, ORIGINAL, now);
        removeNewFields(path);
        var legacyFull = new CourseSync(directory).snapshot(PROVIDER);
        require(legacyFull.completion().at() == now && legacyFull.completion().total() == full.total(),
                "explicit complete legacy counts can be recovered");

        new CourseSync(directory).record(partial, ORIGINAL, now + 1);
        removeNewFields(path);
        var legacyPartial = new CourseSync(directory).snapshot(PROVIDER);
        require(legacyPartial.lastCheckedAt() > 0 && legacyPartial.completion() == null,
                "the old timestamp alone cannot prove complete coverage after a partial report");
    }

    private static void removeNewFields(Path path) throws Exception {
        var properties = new Properties();
        try (var input = Files.newBufferedReader(path)) { properties.load(input); }
        properties.keySet().removeIf(key -> key.toString().startsWith("complete"));
        try (var output = Files.newBufferedWriter(path)) { properties.store(output, null); }
    }

    private static void require(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }
}
