package app.easyddl.android;

import static app.easyddl.android.FirstImportCopy.State.*;

public final class FirstImportCopyCases {
    public static void main(String[] args) {
        String platform = "课程平台样例";
        check(FirstImportCopy.forState(CONNECT, platform, -1, -1).action().equals("连接" + platform));
        check(FirstImportCopy.forState(CONTINUE, platform, -1, -1).title().equals("尚未完成汇入"));
        check(FirstImportCopy.forState(LOGIN, platform, 4, 4).title().contains("登录"));
        check(FirstImportCopy.forState(UNAVAILABLE, platform, 4, 4).body().contains("没有完成检查"));
        check(FirstImportCopy.forState(PARTIAL, platform, 2, 4).body().contains("2 / 4"));
        check(FirstImportCopy.forState(PARTIAL, platform, 4, 4).title().contains("待核对"));
        check(FirstImportCopy.forState(CHECKED, platform, 2, 4).title().contains("待核对"));
        check(FirstImportCopy.forState(CHECKED, platform, -1, -1).title().contains("待核对"));
        check(FirstImportCopy.forState(CHECKED, platform, 0, 0).title().equals("未找到本学期课程"));
        check(FirstImportCopy.forState(CHECKED, platform, 4, 4).title().equals("没有待处理作业"));
        System.out.println("FirstImportCopy: 10 assertions passed");
    }

    private static void check(boolean expected) {
        if (!expected) throw new AssertionError("Incorrect first import state");
    }
}
