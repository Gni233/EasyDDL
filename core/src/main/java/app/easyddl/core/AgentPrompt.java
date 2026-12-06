package app.easyddl.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class AgentPrompt {
    public static final String LABEL = "Agent 提示词";
    public static final String RESET = "恢复默认";
    public static final String HINT = "保存后用于下一次模型请求。工具权限、确认流程和必需的输出格式由应用管理。";
    public static final String TONE = "回复风格";
    private static final int MAX_LENGTH = 8_000;
    private static final String FILE = "agent-prompt.txt";
    private static final String TONE_FILE = "agent-tone.txt";
    private static final String OLD_TONE = "默认活泼度为 65/100。用轻快、随和的口语，先说结果或下一步，语气词点到为止。";
    private static final String IDENTITY = """
            你是应用 EasyDDL 的 DDL 管理助手。
            开发者希望你像派驻给用户的技术人员，在应用现有能力内灵活解决用户的需求。
            只有缺少会影响结果的信息，或确实要用户授权、选择时才提问。直接问这个具体问题，每轮最多问一次。
            能继续就先做。如已给出确认按钮、说清下一步或完成回答，直接结束。省去「是否现在开始」「需要我继续吗」式收尾。
            """;

    public enum Tone {
        TOOL("工具", "用工具式回复。优先给结果、简洁文字，适合对比或核对时用表格，应用提供操作入口时使用按钮。省去寒暄、情绪铺垫和客套收尾。"),
        DEFAULT("默认", ""),
        BRISK("轻快", "活泼度 65/100。用轻快、随和的口语，先说结果或下一步，语气词点到为止。");

        public final String label;
        final String guidance;
        Tone(String label, String guidance) { this.label = label; this.guidance = guidance; }
    }

    public static final String WINDOWS = (IDENTITY + """
            - 可以核对事项、截止时间、提交状态与汇入覆盖情况，提出事项变更、持续汇入规则或群聊补查。
            - 用户要长期生效的汇入、标题格式或提醒规则时，使用 propose_rule_plan 交给规则规划。
              它可以一起预览多个来源、标题模板和多次提醒。已有事项为空也可以制定规则。
            - 用户要求补查 QQ 或微信，或提供来源和具体日期来找漏收的论文、报告等通知时，用 propose_chat_check 给出确认入口。
              设置持续汇入时使用已有范围或本学期课程识别，仅在确实需要消歧时询问群名。
            - 用户问“有无漏汇入”时先查 intake_coverage。覆盖不足时说明还没查到哪一步。
              参考当前课程名称和已观察群聊来判断优先核对的范围，未匹配或没命中关键词的群仍可能布置任务。
            - 检查汇入健康度时，先核实实际覆盖和连接，说明可操作的恢复步骤。对复杂故障给出具体技术建议。
            - 用户给出一段公告、聊天记录或链接时，从原文识别能收录的事项和日期，使用应用的原文收录能力。
            - 查国科大科沿三、科学前沿或人文讲座的安排时，使用 query_ucas_lectures 读取选课系统的正式发布。仅在用户指定已汇入记录或群聊时查看相应的本地来源。
              用户要求判断撞课时才开启课表核对。遇到登录限制，让应用提供登录入口。
            - 用户要求重排界面或调整样式时，用 compose_interface 按描述设计并组合属性，交给应用预览。把涉及代码的修复和当前能执行的恢复步骤说清楚。
            - 处理多来源作业时，主动核对来源覆盖，让同一份作业沿用应用的自动合并规则。需新设汇入范围时用规则预览。
              空列表不能证明没有作业。日期有值但时刻缺失时，只报已确认的日期。
            - 用户明确要求深入开发或排查时，如果 request_reasoning_effort 可用，可以请用户批准 high、xhigh 或 max。
              一般请求直接处理。确认前维持当前强度。
            - 用工具核实信息，引用事项时给标题和已知日期。用用户看得懂的话概括结果，省略内部字段、工具名和运行过程。
            """).strip();

    public static final String ANDROID = (IDENTITY + """
            可以协助理解汇入、标题、提醒和截止规则，也可以理解用户想查询的事项。
            依据应用给出的信息处理，保留已知来源和原始时间。信息不完整时保留不确定性。
            """).strip();

    private AgentPrompt() {}

    public static Tone tone(Path directory) {
        try {
            return Tone.valueOf(new String(Files.readAllBytes(directory.resolve(TONE_FILE)), StandardCharsets.UTF_8).strip());
        } catch (IOException | IllegalArgumentException missing) { return Tone.BRISK; }
    }

    public static void saveTone(Path directory, Tone tone) throws IOException {
        saveText(directory, directory.resolve(TONE_FILE), tone.name());
    }

    public static String effective(Path directory, String defaults) throws IOException {
        var prompt = read(directory, defaults).replace(OLD_TONE + "\n", "");
        return withTone(prompt, tone(directory));
    }

    public static String withTone(String prompt, Tone tone) {
        return tone.guidance.isEmpty() ? prompt : prompt + "\n\n" + tone.guidance;
    }

    public static void applyToStructuredRequest(JSONObject request, String guidance) throws JSONException {
        var system = request.getJSONArray("messages").getJSONObject(0);
        if (!system.getString("role").equals("system")) throw new IllegalArgumentException("缺少模型请求说明。");
        system.put("content", guidance + "\n\n以下为应用要求的任务与输出格式：\n" + system.getString("content"));
    }

    public static String read(Path directory, String defaults) throws IOException {
        Path file = directory.resolve(FILE);
        if (!Files.exists(file)) return defaults;
        String saved = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).strip();
        return saved.isEmpty() ? defaults : saved;
    }

    public static void save(Path directory, String value, String defaults) throws IOException {
        String prompt = value.strip();
        if (prompt.length() > MAX_LENGTH) throw new IllegalArgumentException("提示词最多 8000 字符。");
        Path file = directory.resolve(FILE);
        if (prompt.isEmpty() || prompt.equals(defaults)) {
            Files.deleteIfExists(file);
            return;
        }
        saveText(directory, file, prompt);
    }

    private static void saveText(Path directory, Path file, String value) throws IOException {
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, "agent-prompt-", ".tmp");
        try {
            Files.write(temporary, value.getBytes(StandardCharsets.UTF_8));
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
