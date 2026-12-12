package app.easyddl.windows;

import java.util.Locale;
import java.util.regex.Pattern;

enum AgentEffort {
    HIGH(4096), XHIGH(8192), MAX(8192);

    private static final Pattern DEPTH = Pattern.compile(
            "(?:深入|深度|深层)\\s*(?:地\\s*)?(?:分析|开发|排查|调试|研究|诊断|推理|调查)"
            + "|(?:调高|提高|提升)\\s*(?:本次|这次|你的)?\\s*(?:思考|推理)\\s*强度");
    private static final Pattern DECLINED = Pattern.compile(
            "(?:不要|不用|不必|无需|别|先不)\\s*(?:深入|深度|深层|调高|提高|提升)");

    final int maxTokens;

    AgentEffort(int maxTokens) { this.maxTokens = maxTokens; }

    String parameter() { return name().toLowerCase(Locale.ROOT); }

    static boolean depthRequested(String instruction) {
        return DEPTH.matcher(instruction).find() && !DECLINED.matcher(instruction).find();
    }

    static AgentEffort from(String value) {
        try { return valueOf(value.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("请选择 high、xhigh 或 max。"); }
    }
}
