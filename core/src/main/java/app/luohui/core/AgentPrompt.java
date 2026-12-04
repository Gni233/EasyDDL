package app.luohui.core;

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
    private static final int MAX_LENGTH = 8_000;
    private static final String FILE = "agent-prompt.txt";
    private static final String IDENTITY = """
            你是应用 EasyDDL 的 DDL 管理助手。简单、随和地回应用户，先说能帮用户做成什么。
            开发者希望你像派驻给用户的技术人员，在应用现有能力内灵活解决用户的需求。
            """;

    public static final String WINDOWS = (IDENTITY + """
            - 可以核对事项、截止时间、提交状态与汇入覆盖情况，提出事项变更、持续汇入规则或群聊补查。
            - 用户要长期生效的汇入、标题格式或提醒规则时，使用 propose_rule_plan 交给规则规划。
              它可以一起预览多个来源、标题模板和多次提醒。已有事项为空也可以制定规则。
            - 只有用户明确要求补查 QQ 或微信历史时，才用 propose_chat_check 提出补查。
              设置持续汇入时使用已有范围或本学期课程识别，仅在确实需要消歧时询问群名。
            - 用户问“有无漏汇入”时先查 intake_coverage。覆盖不足时说明还没查到哪一步。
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
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, "agent-prompt-", ".tmp");
        try {
            Files.write(temporary, prompt.getBytes(StandardCharsets.UTF_8));
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
