package app.easyddl.android;

/** Separates local weekly history from the outcome of a manual source check. */
final class SourceCheckSummary {
    private SourceCheckSummary() {}

    static String weeklyScope(boolean recordedWholeWeek, boolean trackingStarted, int newItems) {
        if (!recordedWholeWeek) return trackingStarted
                ? "本周记录不完整，只显示已经在本机记录的收录。"
                : "本机尚无收录时间记录。";
        if (newItems == 0) return "本周本机未记录新增事项；不代表来源没有更新。";
        return "本周数据来自本机收录记录，不是本次检查结果。";
    }

    /** Empty means the displayed, exact count can be spoken without a replacement. */
    static String weeklyValueSpeech(boolean recordedWholeWeek, boolean trackingStarted, int count, String localizedCount) {
        if (recordedWholeWeek) return "";
        if (count > 0) return "至少 " + localizedCount + " 条；本周记录不完整";
        return trackingStarted ? "本周记录不完整，暂无可报条数" : "本机尚无收录时间记录";
    }
}
