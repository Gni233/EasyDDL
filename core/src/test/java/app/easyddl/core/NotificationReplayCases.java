package app.easyddl.core;

import java.nio.file.Files;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

public final class NotificationReplayCases {
    public static void main(String[] args) throws Exception {
        var path = Files.createTempDirectory("application-notification-coverage-");
        var rule = Intake.Rule.defaults();
        var kinds = EnumSet.of(Intake.Kind.HOMEWORK, Intake.Kind.EVENT);
        var binding = new AppNotice.Binding("fixture.courses", "课程应用", new Intake.Scope(kinds, List.of()));
        var named = new SourceCoverage.Named(Intake.Source.APP, binding.identity(), binding.label());
        var apps = Map.of(binding.identity(), binding);
        long originalAt = 100;
        var original = NotificationReplay.NamedRequest.begin(named, rule, apps, originalAt);
        var check = new NotificationReplay.Check(named.key(), originalAt, NotificationReplay.Outcome.CHECKED,
                new NotificationReplay.Count(2, 1), List.of(new AgendaSelection.Ref(1, "test-delivery-reference")));
        NotificationReplay.rememberApplication(path, original, check);
        var restored = NotificationReplay.checkedApplication(path, original);
        require(restored != null && restored.latest().count().equals(check.count()) && restored.lastBodyReadAt() == originalAt
                && restored.latest().refs().isEmpty(), "recover the exact check and body time without persisting local agenda references");

        var category = new SourceCoverage.Named(named.source(), named.identity(), named.label(), Intake.Kind.HOMEWORK);
        var subset = NotificationReplay.NamedRequest.begin(category, rule, apps, originalAt + 1);
        NotificationReplay.rememberApplication(path, subset, new NotificationReplay.Check(named.key(), originalAt + 1,
                NotificationReplay.Outcome.CHECKED, new NotificationReplay.Count(4, 0)));
        require(NotificationReplay.checkedApplication(path, subset) == null
                && NotificationReplay.checkedApplication(path, original).equals(restored), "a category check leaves full-app coverage untouched");

        NotificationReplay.rememberApplication(path, original, new NotificationReplay.Check(named.key(), originalAt + 2,
                NotificationReplay.Outcome.CHECKED, NotificationReplay.Count.NONE));
        var empty = NotificationReplay.checkedApplication(path, original);
        require(empty.latest().at() == originalAt + 2 && empty.latest().count().readable() == 0 && empty.lastBodyReadAt() == originalAt,
                "an empty check records the latest attempt and preserves the last successful body read");
        NotificationReplay.rememberApplication(path, original, new NotificationReplay.Check(named.key(), originalAt + 3,
                NotificationReplay.Outcome.UNAVAILABLE, NotificationReplay.Count.NONE));
        NotificationReplay.rememberApplication(path, original, check);
        var failed = NotificationReplay.checkedApplication(path, original);
        require(failed.latest().outcome() == NotificationReplay.Outcome.UNAVAILABLE && failed.lastBodyReadAt() == originalAt,
                "an older result cannot erase a newer unavailable attempt");

        var changed = new AppNotice.Binding(binding.identity(), binding.label(), new Intake.Scope(kinds, List.of("实验室")));
        var next = NotificationReplay.NamedRequest.begin(named, rule, Map.of(changed.identity(), changed), originalAt + 4);
        var another = new AppNotice.Binding("fixture.other", binding.label(), binding.scope());
        var second = NotificationReplay.NamedRequest.begin(new SourceCoverage.Named(named.source(), another.identity(), another.label()),
                rule, Map.of(another.identity(), another), originalAt + 4);
        require(NotificationReplay.checkedApplication(path, next) == null && NotificationReplay.checkedApplication(path, second) == null,
                "scope edits and same-name application identities keep separate histories");
        NotificationReplay.rememberApplication(path, second, check);
        require(NotificationReplay.checkedApplication(path, second) == null, "a different application's check cannot enter this record");
        System.out.println("PASS application notification coverage survives restart and keeps exact scope, attempts, and body evidence");

        var legacyApplication = path.resolve("application-notification-replay-" + named.key() + ".txt");
        Files.writeString(legacyApplication, original.scope() + "\t103\tUNAVAILABLE\t0\t0\t100");
        require(NotificationReplay.checkedApplication(path, original).equals(failed),
                "the prior Windows application format retains its independent check and body evidence");
        NotificationReplay.rememberApplicationBody(path, original, 110);
        NotificationReplay.rememberApplicationBody(path, subset, 120);
        var applicationLive = NotificationReplay.checkedApplication(path, original);
        require(applicationLive.latest().equals(failed.latest()) && applicationLive.lastBodyReadAt() == 110
                && NotificationReplay.checkedApplication(path, subset) == null,
                "whole-application live coverage preserves older attempts and ignores narrower evidence");
        NotificationReplay.rememberApplication(path, original, new NotificationReplay.Check(named.key(), 111,
                NotificationReplay.Outcome.PARTIAL, new NotificationReplay.Count(1, 0)));
        var partiallyRead = NotificationReplay.checkedApplication(path, original);
        require(partiallyRead.latest().outcome() == NotificationReplay.Outcome.PARTIAL && partiallyRead.lastBodyReadAt() == 111,
                "partial replay proves at least one read without marking a whole check complete");
        NotificationReplay.rememberApplicationBody(path, second, 121);
        var liveOnly = NotificationReplay.checkedApplication(path, second);
        require(liveOnly.latest() == null && liveOnly.lastBodyReadAt() == 121
                && NotificationReplay.checkedApplication(path, original).equals(partiallyRead)
                && NotificationReplay.checkedApplication(path, next) == null,
                "same-name apps and revised scopes cannot interfere with standalone live coverage");
        System.out.println("PASS legacy Windows application records and current standalone live body evidence coexist");

        var source = Intake.Source.WECHAT;
        var scope = NotificationReplay.scope(rule, source);
        var legacy = path.resolve("notification-replay-wechat.txt");
        Files.writeString(legacy, scope + "\t100\tCHECKED\t1\t0");
        require(NotificationReplay.checkedCoverage(path, rule, source).lastBodyReadAt() == 100,
                "older coverage records retain positive body evidence");
        NotificationReplay.remember(path, source, new NotificationReplay.Check(scope, 120,
                NotificationReplay.Outcome.CHECKED, NotificationReplay.Count.NONE));
        var noBody = NotificationReplay.checkedCoverage(path, rule, source);
        require(noBody.latest().at() == 120 && noBody.lastBodyReadAt() == 100,
                "a newer empty check keeps the previous real body time");
        NotificationReplay.remember(path, source, new NotificationReplay.Check(scope, 110,
                NotificationReplay.Outcome.PARTIAL, new NotificationReplay.Count(1, 0)));
        var late = NotificationReplay.checkedCoverage(path, rule, source);
        require(late.latest().at() == 120 && late.lastBodyReadAt() == 110, "late evidence does not replace the newer check");
        NotificationReplay.rememberBody(path, source, scope, 130);
        NotificationReplay.rememberBody(path, source, scope, 125);
        var live = NotificationReplay.checkedCoverage(path, rule, source);
        require(live.latest().at() == 120 && live.lastBodyReadAt() == 130,
                "a newer live body is an independent record and survives later reads");
        require(NotificationReplay.checkedCoverage(path, rule.withFilterWords(List.of("排除"), List.of()), source) == null,
                "a change to the filter clears coverage for that scope");

        var qq = Intake.Source.QQ;
        var qqScope = NotificationReplay.scope(rule, qq);
        NotificationReplay.rememberBody(path, qq, qqScope, 123);
        require(NotificationReplay.checked(path, rule, qq) == null
                && NotificationReplay.checkedCoverage(path, rule, qq).lastBodyReadAt() == 123,
                "a live body with no replay remains distinct from a replay result");
        System.out.println("PASS QQ and WeChat preserve actual scoped body reads independently of retained-notification checks");
    }

    private static void require(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }
}
