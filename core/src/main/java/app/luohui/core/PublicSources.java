package app.luohui.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

final class PublicSources {
    static final String UCAS_NOTICES = "https://www.ucas.ac.cn/tz/index.htm";
    private static final String PUBLISHERS = "北京大学|北大|首都师范大学|首都师大|首师大|中国科学院大学|国科大|ucas";
    private static final String NATIVE = Intake.QQ_SOURCE.pattern() + "|微信|学习通|超星|国科大在线";
    private static final Pattern CLAUSE = Pattern.compile("[，,、。；;\\r\\n]|以及|并且|[和及](?=\\s*(?:" + NATIVE
            + "|网页|网站|github|" + PUBLISHERS + "))");
    private static final Pattern PRIVATE = Pattern.compile("私有|群聊|内部|登录后|手动导入");
    private static final Pattern EXCLUDED = Pattern.compile(
            "(?:不|别|不要|不用|无需)(?:收(?!费)|跟进|汇入|关注)|(?:取消|关闭|停止)(?:跟进|汇入|关注)|排除");
    private static final Pattern NATIVE_SOURCE = Pattern.compile(NATIVE);
    private static final Pattern QUALIFIER = Pattern.compile("^\\s*(?:(?:只|仅)(?:收|汇入|跟进)|关键词|包含|不限关键词|清除关键词)");
    private static final Pattern NOTICE = Pattern.compile("公告|公示|通知|报名");
    private static final Pattern RELEASE = Pattern.compile("发布|新版本|版本更新|release");
    private static final Pattern GITHUB = Pattern.compile("(?<![a-z0-9_./-])github(?![a-z0-9_./-])");
    private static final Pattern REPOSITORY = Pattern.compile(
            "(?<![a-z0-9_.@/:-])([a-z0-9](?:[a-z0-9-]{0,37}[a-z0-9])?)/([a-z0-9_.-]{1,100})(?![a-z0-9_./-])");

    private record Publisher(Pattern name, String label, String address) {
        Publisher(String names, String section, String label, String address) {
            this(Pattern.compile("(?:" + names + ")\\s*(?:的\\s*)?(?:" + section + ")"), label, address);
        }
    }

    private static final String UCAS = "中国科学院大学|国科大|ucas";
    private static final Publisher[] NOTICE_PUBLISHERS = {
            new Publisher("北京大学|北大", "教务", "北京大学教务部", "https://dean.pku.edu.cn/web/notice.php"),
            new Publisher("首都师范大学|首都师大|首师大", "教务", "首都师范大学教务处", "https://jwc.cnu.edu.cn/tzgg/index.htm"),
            new Publisher(UCAS, "本科教育网|本科教务", "中国科学院大学本科教育网", "https://bkjy.ucas.ac.cn/index.php/tzgg"),
            new Publisher(UCAS, "(?:官网|官方)?\\s*(?:通知|公告|公示)", "中国科学院大学通知公告", UCAS_NOTICES)
    };

    record Target(String label, String address, boolean release, String clause) {
        EnumSet<Intake.Kind> defaultKinds() {
            return release ? EnumSet.of(Intake.Kind.REFERENCE) : EnumSet.allOf(Intake.Kind.class);
        }
    }

    private PublicSources() {}

    static String[] clauses(String instruction) { return CLAUSE.split(instruction); }
    static boolean mentionsChatOrCourse(String text) { return NATIVE_SOURCE.matcher(text).find(); }

    static boolean canSuggest(String clause) {
        var source = sourcePart(clause);
        return !source.isBlank() && !PRIVATE.matcher(source).find() && namedClause(source).isEmpty();
    }

    static List<Target> namedClause(String clause) {
        String text = sourcePart(Intake.normalize(FeedReader.withoutLinks(clause)));
        if (mentionsChatOrCourse(text) || PRIVATE.matcher(text).find()) return Collections.emptyList();
        var targets = new ArrayList<Target>();
        if (NOTICE.matcher(text).find()) {
            for (var publisher : NOTICE_PUBLISHERS) {
                if (publisher.name.matcher(text).find()) targets.add(new Target(publisher.label, publisher.address, false, text));
            }
        }
        if (GITHUB.matcher(text).find() && RELEASE.matcher(text).find()) {
            var repositories = REPOSITORY.matcher(text);
            while (repositories.find()) {
                String repo = repositories.group(2).replaceFirst("\\.+$", "");
                if (repo.isEmpty()) continue;
                String path = repositories.group(1) + "/" + repo;
                targets.add(new Target("GitHub " + path + " 的版本发布", "https://github.com/" + path + "/releases.atom", true, text));
            }
        }
        return targets;
    }

    static List<Target> requested(String instruction) {
        var addresses = FeedReader.mentionedAddresses(instruction);
        String masked = maskAddresses(instruction, addresses);
        var targets = new LinkedHashMap<String, Target>();
        var clauses = clauses(Intake.normalize(masked));
        for (int index = 0; index < addresses.size(); index++) {
            String address = addresses.get(index);
            String marker = addressLabel(index);
            for (int i = 0; i < clauses.length; i++) {
                String clause = clauses[i];
                if (!sourcePart(clause).contains(marker)) continue;
                targets.putIfAbsent(address, new Target("", address, false, qualified(clauses, i).replace(marker, " ")));
            }
        }
        for (int i = 0; i < clauses.length; i++) {
            if (clauses[i].contains("「网页源 ")) continue;
            for (Target target : namedClause(clauses[i])) {
                targets.putIfAbsent(target.address, new Target(target.label, target.address, target.release, qualified(clauses, i)));
            }
        }
        return new ArrayList<>(targets.values());
    }

    static String sourcePart(String clause) {
        var exclusion = EXCLUDED.matcher(clause);
        if (!exclusion.find()) return clause;
        String after = clause.substring(exclusion.end()).strip();
        if (after.matches("[啊吧了呀。！!\\s]*")) return "";
        return clause.substring(0, exclusion.start());
    }

    private static String qualified(String[] clauses, int index) {
        var phrase = new StringBuilder(clauses[index]);
        for (int i = index + 1; i < clauses.length; i++) {
            String next = clauses[i];
            if (!QUALIFIER.matcher(next).find() || next.contains("「网页源 ") || mentionsChatOrCourse(next)
                    || !namedClause(next).isEmpty()) break;
            phrase.append('，').append(next);
        }
        return phrase.toString();
    }

    static String addressLabel(int index) { return "「网页源 " + (index + 1) + "」"; }

    static String maskAddresses(String instruction, List<String> addresses) {
        // Replace longest references first to keep two URLs with a shared prefix distinct.
        var indexes = new ArrayList<Integer>();
        for (int index = 0; index < addresses.size(); index++) indexes.add(index);
        indexes.sort((left, right) -> Integer.compare(addresses.get(right).length(), addresses.get(left).length()));
        for (int index : indexes) instruction = instruction.replace(addresses.get(index), addressLabel(index));
        return instruction;
    }
}
