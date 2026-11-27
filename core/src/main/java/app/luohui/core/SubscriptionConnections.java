package app.luohui.core;

import app.luohui.core.Intake.Kind;
import app.luohui.core.Intake.Rule;
import app.luohui.core.Intake.Source;

public record SubscriptionConnections(boolean notifications, Course course, boolean web, boolean needsFeedAddress) {
    public enum Course { NONE, CHOOSE, CHAOXING, UCAS }

    public static SubscriptionConnections afterConfirmation(Rule previous, Rule applied, String instruction) {
        String text = Intake.normalize(FeedReader.withoutLinks(instruction));
        boolean scopeChanged = !previous.sources().equals(applied.sources()) || !previous.kinds().equals(applied.kinds())
                || !previous.keywords().equals(applied.keywords()) || !previous.scopes().equals(applied.scopes());
        boolean campusNamed = text.contains("国科大") || text.contains("ucas");
        boolean chaoxingNamed = text.contains("学习通") || text.contains("超星");
        boolean courseNamed = campusNamed || chaoxingNamed || text.contains("课程平台");
        boolean chatNamed = text.contains("qq") || text.contains("微信");
        boolean webNamed = text.contains("网页") || text.contains("网站") || text.contains("rss") || text.contains("atom")
                || !FeedReader.mentionedAddresses(instruction).isEmpty();
        boolean allSourcesNamed = text.contains("全部来源") || text.contains("所有来源");
        var sources = applied.sources();
        boolean usesNotifications = sources.contains(Source.QQ) || sources.contains(Source.WECHAT) || sources.contains(Source.CHAOXING);
        boolean notifications = usesNotifications && (scopeChanged || chatNamed || courseNamed || allSourcesNamed);

        Course course = Course.NONE;
        Rule newCourse = applied.forSource(Source.CHAOXING);
        Rule oldCourse = previous.forSource(Source.CHAOXING);
        boolean courseChanged = !newCourse.kinds().equals(oldCourse.kinds()) || !newCourse.keywords().equals(oldCourse.keywords());
        if (newCourse.kinds().contains(Kind.HOMEWORK) && (courseNamed || courseChanged || allSourcesNamed)) {
            if (campusNamed) course = Course.UCAS;
            else if (chaoxingNamed) course = Course.CHAOXING;
            else course = Course.CHOOSE;
        }

        boolean web = sources.contains(Source.IMPORT) && (webNamed || scopeChanged || allSourcesNamed);
        boolean needsAddress = web && (webNamed || allSourcesNamed || !previous.sources().contains(Source.IMPORT));
        return new SubscriptionConnections(notifications, course, web, needsAddress);
    }
}
