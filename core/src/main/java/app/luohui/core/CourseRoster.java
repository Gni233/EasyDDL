package app.luohui.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public record CourseRoster(String term, List<String> names, long verifiedAt) {
    private static final long MAX_AGE = TimeUnit.DAYS.toMillis(7);
    private static final String FILE = "current-course-roster.properties";
    private static final Pattern TERM = Pattern.compile("(20[0-9]{2})-(20[0-9]{2})([秋春夏冬])季学期");
    private static final Pattern C_LANGUAGE = Pattern.compile("c(?:语言)?程序设计(?:基础)?");
    private static final Pattern GROUP_SUFFIX = Pattern.compile("(?:教学群|课程群|作业群|班级群|群)$");

    public CourseRoster { names = Collections.unmodifiableList(new ArrayList<>(names)); }

    public static CourseRoster verified(String term, List<String> titles, long now) {
        String normalized = ChatGroups.key(term).replace('–', '-').replace('—', '-');
        if (!TERM.matcher(normalized).matches() || titles.size() > 120) return null;
        var names = new TreeMap<String, String>();
        var ambiguous = new HashSet<String>();
        for (String raw : titles) {
            String title = raw.trim();
            String key = ChatGroups.key(title);
            if (key.length() < 2 || title.length() > 60 || title.codePoints().anyMatch(Character::isISOControl)) continue;
            if (C_LANGUAGE.matcher(key).matches()) { title = "C语言"; key = "c语言"; }
            if (names.putIfAbsent(key, title) != null) ambiguous.add(key);
        }
        ambiguous.forEach(names::remove);
        return new CourseRoster(normalized, new ArrayList<>(names.values()), now);
    }

    public String scope() { return term + '\n' + String.join("\n", names); }

    public String courseForGroup(String title) {
        if (title.isEmpty() || title.length() > 200 || title.codePoints().anyMatch(Character::isISOControl)) return null;
        var parsed = TERM.matcher(term);
        if (!parsed.matches()) return null;
        String season = parsed.group(3);
        String year = parsed.group(season.equals("春") || season.equals("夏") ? 2 : 1);
        String termLabel = "(?:" + Pattern.quote(term) + "|(?:" + year + '|' + year.substring(2) + ")年?" + season + "(?:季学期|季)?)";
        String punctuation = "[-_·:()【】\\[\\]]*";
        String name = ChatGroups.key(title).replaceFirst("^" + termLabel + punctuation, "")
                .replaceFirst(punctuation + termLabel + "\\)?$", "");
        name = GROUP_SUFFIX.matcher(name).replaceFirst("");
        if (C_LANGUAGE.matcher(name).matches()) name = "c语言";
        for (String course : names) if (ChatGroups.key(course).equals(name)) return course;
        return null;
    }

    public static CourseRoster read(Path directory, long now) {
        try (var input = Files.newInputStream(directory.resolve(FILE))) {
            var data = new Properties();
            data.load(input);
            long at = Long.parseLong(data.getProperty("at", "0"));
            if (at <= 0 || now < at || now - at > MAX_AGE) return null;
            var titles = Arrays.asList(data.getProperty("names", "").split("\n"));
            return verified(data.getProperty("term", ""), titles, at);
        } catch (IOException | IllegalArgumentException unavailable) { return null; }
    }

    public void save(Path directory) throws IOException {
        var data = new Properties();
        data.setProperty("term", term);
        data.setProperty("at", Long.toString(verifiedAt));
        data.setProperty("names", String.join("\n", names));
        Path temporary = Files.createTempFile(directory, "course-roster-", ".tmp");
        try {
            try (var out = Files.newOutputStream(temporary)) { data.store(out, null); }
            try { Files.move(temporary, directory.resolve(FILE), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(temporary, directory.resolve(FILE), StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }
}
