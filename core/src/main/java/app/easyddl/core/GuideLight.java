package app.easyddl.core;

/** Shared optical layout in logical pixels. The light never defines a click target. */
public final class GuideLight {
    public static final int ENTRY_MS = 460;
    public static final String HEADING = "把作业放上时间轴";
    public static final String EXPLANATION = "登录后，自动汇入本学期的作业和截止时间";
    public static final String CONNECT = "连接国科大在线";
    public static final String DEMO = "先看示例";
    public static final String SKIP = "跳过引导";

    public static float[] stops() { return new float[] {0f, .42f, .53f, .62f, .75f, .89f, 1f}; }

    /** Transparent central disc, feathered shoulder, and a quiet neutral perimeter. */
    public static int[] colors(boolean dark) {
        int grey = dark ? 0x030303 : 0x343434;
        int[] values = dark ? new int[]{0,0,12,53,119,176,197} : new int[]{0,0,10,38,84,125,142};
        for (int i = 0; i < values.length; i++) values[i] = (values[i] << 24) | grey;
        return values;
    }

    public static float opening(float width, float height, float fraction) {
        float diameter = (float) Math.hypot(width, height);
        float settled = Math.max(294f, Math.min(455f, Math.min(width * .69f, height * .66f)));
        float left = 1f - Math.max(0f, Math.min(1f, fraction));
        return settled + Math.max(0, diameter * 1.12f - settled) * left * left * left;
    }

    public static float target(float width, float height) {
        return Math.max(68f, (float) Math.hypot(Math.min(240, width), Math.min(100, height)) * 1.08f);
    }
    private GuideLight() {}
}
