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
    private static final Pattern PRIVATE_OR_EXCLUDED = Pattern.compile("私有|群聊|内部|登录后|手动导入|不收|不跟进|不汇入|不要|排除|停止");
    private static final Pattern NATIVE_SOURCE = Pattern.compile(NATIVE);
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

    record Target(String label, String address, boolean release) {
        EnumSet<Intake.Kind> defaultKinds() {
            return release ? EnumSet.of(Intake.Kind.REFERENCE) : EnumSet.allOf(Intake.Kind.class);
        }
        String preview() { return label.isEmpty() ? address : label + "\n" + address; }
    }

    private PublicSources() {}

    static String[] clauses(String instruction) { return CLAUSE.split(instruction); }
    static boolean mentionsChatOrCourse(String text) { return NATIVE_SOURCE.matcher(text).find(); }

    static List<Target> namedClause(String clause) {
        String text = Intake.normalize(FeedReader.withoutLinks(clause));
        if (mentionsChatOrCourse(text) || PRIVATE_OR_EXCLUDED.matcher(text).find()) return Collections.emptyList();
        var targets = new ArrayList<Target>();
        if (NOTICE.matcher(text).find()) {
            for (var publisher : NOTICE_PUBLISHERS) {
                if (publisher.name.matcher(text).find()) targets.add(new Target(publisher.label, publisher.address, false));
            }
        }
        if (GITHUB.matcher(text).find() && RELEASE.matcher(text).find()) {
            var repositories = REPOSITORY.matcher(text);
            while (repositories.find()) {
                String repo = repositories.group(2).replaceFirst("\\.+$", "");
                if (repo.isEmpty()) continue;
                String path = repositories.group(1) + "/" + repo;
                targets.add(new Target("GitHub " + path + " 的版本发布", "https://github.com/" + path + "/releases.atom", true));
            }
        }
        return targets;
    }

    static List<Target> requested(String instruction) {
        var targets = new LinkedHashMap<String, Target>();
        for (String address : FeedReader.mentionedAddresses(instruction)) targets.put(address, new Target("", address, false));
        for (String clause : clauses(Intake.normalize(instruction))) {
            if (!FeedReader.mentionedAddresses(clause).isEmpty()) continue;
            for (Target target : namedClause(clause)) targets.putIfAbsent(target.address, target);
        }
        return new ArrayList<>(targets.values());
    }
}
