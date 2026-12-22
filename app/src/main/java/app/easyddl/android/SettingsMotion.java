package app.easyddl.android;

import app.easyddl.core.InterfaceStyle;
import java.io.IOException;
import java.nio.file.Path;

/** The Android settings UI edits the existing appearance preference; the system can still suppress motion. */
final class SettingsMotion {
    static final String FOLLOW_SYSTEM = "跟随系统";
    static final String REDUCE = "减少动效";

    private SettingsMotion() {}

    static boolean enabled(boolean followsSystem, boolean systemAllowsMotion) {
        return followsSystem && systemAllowsMotion;
    }

    static String status(boolean followsSystem, boolean systemAllowsMotion) {
        if (!followsSystem) return REDUCE + " · 应用内过渡已减少";
        return FOLLOW_SYSTEM + (systemAllowsMotion ? " · 应用内过渡可用" : " · Android 已关闭动画");
    }

    static String savedStatus(boolean followsSystem, boolean systemAllowsMotion) {
        return "已保存：" + status(followsSystem, systemAllowsMotion);
    }

    static void save(Path directory, boolean followsSystem) throws IOException {
        InterfaceStyle.saveMotion(directory, followsSystem);
    }
}
