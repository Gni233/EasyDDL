package app.easyddl.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashSet;
import java.util.Collections;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

public final class CourseProgress {
    private static final long MAX_AGE = 2 * 60 * 60_000L;
    private static final int MAX_COURSES = 120;
    private final Path file;

    public CourseProgress(Path directory, String provider) {
        if (!provider.equals("UCAS") && !provider.equals("CHAOXING")) throw new IllegalArgumentException("Invalid course provider");
        file = directory.resolve("course-progress-" + provider.toLowerCase(Locale.ROOT) + ".properties");
    }

    public record Checkpoint(String catalog, Set<String> checked, long started) {
        public Checkpoint {
            checked = Collections.unmodifiableSet(new LinkedHashSet<>(checked));
        }

        public String wire() { return catalog + '\n' + String.join("\n", checked); }
    }

    public Checkpoint read(String scope, long now) {
        try (var input = Files.newInputStream(file)) {
            var values = new Properties();
            values.load(input);
            if (!hash(scope).equals(values.getProperty("scope"))) return null;
            String catalog = values.getProperty("catalog", "");
            long started = Long.parseLong(values.getProperty("started", "0"));
            if (!validKey(catalog) || started <= 0 || now < started || now - started >= MAX_AGE) return null;
            var checked = new LinkedHashSet<String>();
            for (String course : values.getProperty("checked", "").split("\n")) {
                if (course.isEmpty()) continue;
                if (!validKey(course) || checked.size() >= MAX_COURSES) return null;
                checked.add(course);
            }
            return new Checkpoint(catalog, checked, started);
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        }
    }

    public Checkpoint remember(String scope, String catalog, Set<String> courses, long now) throws IOException {
        if (!validKey(catalog) || courses.stream().anyMatch(course -> !validKey(course))) {
            throw new IllegalArgumentException("Invalid course checkpoint");
        }
        var current = read(scope, now);
        long started = now;
        var checked = new LinkedHashSet<String>();
        if (current != null && current.catalog().equals(catalog)) {
            started = current.started();
            checked.addAll(current.checked());
        }
        int before = checked.size();
        for (String course : courses) {
            if (checked.size() == MAX_COURSES) break;
            checked.add(course);
        }
        var next = new Checkpoint(catalog, checked, started);
        if (checked.size() == before) return next;
        var values = new Properties();
        values.setProperty("scope", hash(scope));
        values.setProperty("catalog", catalog);
        values.setProperty("started", Long.toString(started));
        values.setProperty("checked", String.join("\n", checked));
        Path temporary = Files.createTempFile(file.getParent(), "course-progress-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) { values.store(output, null); }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        return next;
    }

    public void clear() throws IOException { Files.deleteIfExists(file); }

    public static boolean validKey(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    public static String hash(String key) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            var hex = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                hex.append(Character.forDigit((value & 0xff) >>> 4, 16)).append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    public static String scope(Intake.Rule rule) {
        String providers = IntakeConnections.encodeCourseProviders(rule);
        return sharedScope(rule) + (providers.isEmpty() ? "" : "\n课程平台\n" + providers);
    }

    public static String scope(Intake.Rule rule, CourseLinks.Provider provider) {
        return sharedScope(rule) + (rule.courseProviders().isEmpty() ? "" :
                rule.courseHomework(provider) ? "\n课程作业已纳入" : "\n课程作业未纳入");
    }

    private static String sharedScope(Intake.Rule rule) {
        var courses = rule.forSource(Intake.Source.CHAOXING);
        return courses.sources() + "\n" + courses.kinds() + "\n" + String.join("\n", courses.keywords())
                + (courses.requireAllKeywords() ? "\n同时包含" : "")
                + (courses.excludedKeywords().isEmpty() ? "" : "\n排除\n" + String.join("\n", courses.excludedKeywords()))
                + (rule.usesAutomaticQqCourses() ? "\n本学期QQ课程群" : "")
                + groupScope(rule, Intake.Source.QQ) + groupScope(rule, Intake.Source.WECHAT);
    }

    private static String groupScope(Intake.Rule rule, Intake.Source source) {
        var groups = rule.namedHomeworkGroups(source);
        return groups.isEmpty() ? "" : "\n课程群 " + source.name() + '\n' + String.join("\n", new TreeSet<>(groups));
    }
}
