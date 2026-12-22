package app.easyddl.android;

/** Copy for the first-use course import; it never claims that an incomplete check found nothing. */
record FirstImportCopy(String title, String body, String action) {
    enum State { CONNECT, CONTINUE, LOGIN, UNAVAILABLE, PARTIAL, CHECKED }

    static FirstImportCopy forState(State state, String provider, int checked, int total) {
        return switch (state) {
            case CONNECT -> new FirstImportCopy("把作业放上时间轴", "连接课程平台后，自动汇入本学期的作业和截止时间。", "连接" + provider);
            case CONTINUE -> new FirstImportCopy("尚未完成汇入", "打开课程平台，继续连接并检查本学期的作业。", "继续连接" + provider);
            case LOGIN -> new FirstImportCopy("需要登录课程平台", "登录后才能继续检查课程和作业。", "登录" + provider);
            case UNAVAILABLE -> new FirstImportCopy("暂时无法打开课程页", "这次没有完成检查。可以稍后重试。", "重试" + provider);
            case PARTIAL -> pending(provider, checked, total);
            case CHECKED -> {
                if (total < 0 || checked != total) yield pending(provider, checked, total);
                yield total == 0
                        ? new FirstImportCopy("未找到本学期课程", "检查已完成。请确认课程平台当前显示的学期。", "重新检查" + provider)
                        : new FirstImportCopy("没有待处理作业", "上次已检查 " + checked + " 门课。", "重新检查" + provider);
            }
        };
    }

    record GuideCopy(String action, String detail) {}

    /** The original spotlight and its source button use the pre-R5 copy and spacing. */
    static GuideCopy forGuide(State state, String provider, int checked, int total) {
        return switch (state) {
            case CONNECT -> new GuideCopy("连接" + provider, "");
            case CONTINUE -> new GuideCopy("继续连接" + provider, "");
            case LOGIN -> new GuideCopy("登录" + provider, "");
            case UNAVAILABLE -> new GuideCopy("重试" + provider, "课程页暂不可用");
            case PARTIAL -> new GuideCopy("重新检查" + provider, guideIncomplete(checked, total));
            case CHECKED -> new GuideCopy("重新检查" + provider,
                    checked != total || total < 0 ? guideIncomplete(checked, total)
                            : total > 0 ? "上次检查了 " + checked + " 门课，当前没有待处理作业" : "当前学期没有读到课程");
        };
    }

    private static String guideIncomplete(int checked, int total) {
        return checked >= 0 && total >= checked && total > 0
                ? "已检查 " + checked + " / " + total + " 门课，仍有课程待核对" : "还有课程待核对";
    }

    private static FirstImportCopy pending(String provider, int checked, int total) {
        return new FirstImportCopy("还有课程待核对", checked >= 0 && total > checked
                ? "已检查 " + checked + " / " + total + " 门课。"
                : "作业检查尚未完成。", "继续检查" + provider);
    }
}
