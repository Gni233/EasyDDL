package app.easyddl.core;

import java.text.Normalizer;
import java.util.regex.Pattern;

final class MemoryAliases {
    private static final String QUOTED = "「[^」\\r\\n]+」|『[^』\\r\\n]+』|“[^”\\r\\n]+”|\"[^\"\\r\\n]+\"";
    private static final String BARE = "[\\p{L}\\p{N}·&+._()（）\\- \\t]";
    private static final String TERM = "(" + QUOTED + "|" + BARE + "{1,42}?)";
    private static final String NAME = "(" + QUOTED + "|" + BARE + "{1,100}?)";
    private static final Pattern DECLARATION = Pattern.compile("^(?:以后|今后|从现在起)\\s*我(?:在汇入里)?"
            + "(?:说|提到|写)\\s*" + TERM + "\\s*[,，]?\\s*(?:就是指|就指|就是|指的是|指|是)\\s*(.+?)[。.!！]?$");
    private static final Pattern TYPED = Pattern.compile("^(" + SourceAlias.TYPE + "|课程)\\s*" + NAME + "$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SPOKEN_COURSE = Pattern.compile("^" + NAME + "\\s*(?:课程|课)$");
    private static final Pattern COURSE_NOTE = Pattern.compile("^" + TERM + "\\s*是\\s*课程\\s*" + NAME + "的简称$");
    private static final Pattern OLD_COURSE_NOTE = Pattern.compile("^" + TERM + "\\s*是\\s*(.+?)的(?:简称|别名)[。.!！]?$");
    private static final Pattern EXTRA_REQUEST = Pattern.compile("并(?:且)?(?:把|将|给|只|要)|同时|另外|帮我|然后|自动");

    record Alias(String name, String target, String type) {}

    static Alias declaration(String text) {
        var command = DECLARATION.matcher(text.strip());
        if (!command.matches()) return null;
        String alias = InstructionMemory.unquote(command.group(1)).strip();
        if (alias.isEmpty() || alias.length() > 42 || SourceAlias.reserved(alias) || alias.equals("课程")) return null;
        String named = command.group(2).strip();
        var typed = TYPED.matcher(named);
        if (typed.matches()) return named(alias, typed.group(2), typed.group(1));
        var course = SPOKEN_COURSE.matcher(named);
        return course.matches() ? named(alias, course.group(1), "课程") : null;
    }

    private static Alias named(String alias, String rawTarget, String type) {
        String target = InstructionMemory.unquote(rawTarget).strip();
        if (target.isEmpty() || target.length() > 100 || target.contains("」") || alias.contains("」")
                || target.equals(rawTarget) && EXTRA_REQUEST.matcher(target).find()) return null;
        String label = Intake.normalize(type).startsWith("qq") ? "QQ 群" : type;
        return new Alias(alias, target, label);
    }

    static String note(Alias alias) {
        return "「" + alias.name + "」是 " + alias.type + "「" + alias.target + "」的简称";
    }

    static boolean hasName(String note, String name) {
        var course = course(note);
        if (course != null) return Intake.normalize(course.name).equals(Intake.normalize(name));
        var source = SourceAlias.fromNote(note);
        if (source != null) return Intake.normalize(source.alias()).equals(Intake.normalize(name));
        var old = OLD_COURSE_NOTE.matcher(note);
        return old.matches() && SPOKEN_COURSE.matcher(old.group(2)).matches()
                && Intake.normalize(InstructionMemory.unquote(old.group(1))).equals(Intake.normalize(name));
    }

    static AgendaQuery courseQuery(String text, InstructionMemory memory) {
        if (!AgendaQuery.reads(text)) return null;
        String input = Normalizer.normalize(text, Normalizer.Form.NFKC).strip();
        Alias found = null;
        String filters = "";
        boolean ambiguous = false;
        for (String note : memory.notes()) {
            var entry = course(note);
            if (entry == null || found != null && entry.name.length() < found.name.length()) continue;
            String rest = SourceAlias.queryFilters(input, entry.name);
            if (rest == null) continue;
            if (found != null && entry.name.length() == found.name.length()) {
                ambiguous |= !Intake.normalize(entry.target).equals(Intake.normalize(found.target));
                continue;
            }
            found = entry;
            filters = rest;
            ambiguous = false;
        }
        if (found == null) return null;
        if (ambiguous) throw new IllegalArgumentException("课程简称「" + found.name + "」有多个对应名称，请先更新记忆。");
        var query = AgendaQuery.completeLocal(filters);
        return query == null ? null : query.withKeyword(found.target);
    }

    private static Alias course(String note) {
        var match = COURSE_NOTE.matcher(Normalizer.normalize(note, Normalizer.Form.NFKC));
        if (!match.matches()) return null;
        String alias = InstructionMemory.unquote(match.group(1)).strip();
        if (alias.isEmpty() || SourceAlias.reserved(alias) || alias.equals("课程")) return null;
        return named(alias, match.group(2), "课程");
    }

    private MemoryAliases() {}
}
