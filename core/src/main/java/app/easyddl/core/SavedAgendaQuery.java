package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

public record SavedAgendaQuery(String name, AgendaQuery query) {
    public static final String LIST = "常用查询";
    public static final String SAVE = "存为常用查询";
    public static final String NAME_HINT = "查询名称，例如晨间作业";
    public static final String SHARE_APPLICATION_QUERY = "同步这条查询到其他设备";
    public static final String MISSING = "请先查一次事项，再存为常用查询。";
    public static final String SAVED = "已保存常用查询。";
    public static final String REMOVED = "已移除常用查询。";
    public static final String STALE = "这条常用查询已变化，请打开最新内容后再试。";
    static final String NOT_FOUND = "找不到这条常用查询，可在「汇入 → 记忆」查看。";
    public static final String REPLACE = "替换常用查询";
    public static final String REMOVE = "移除常用查询";
    static final int LIMIT = 12;
    private static final String POLITE = "^(?:请(?:帮我)?|帮我|我想)?\\s*";
    private static final String BEFORE = "(?:刚才|刚刚|上次|这次|本次|这个)(?:的)?(?:事项)?查询";
    private static final Pattern SAVE_COMMAND = Pattern.compile(POLITE + "(?:(?:把|将)?\\s*" + BEFORE
            + "\\s*(?:存为|保存为|记为|记作|命名为)|(?:保存|记住)\\s*" + BEFORE + "\\s*(?:为|叫|命名为))\\s*[:：]?\\s*(.+?)[。；！!？?]*$");
    private static final String OPEN_VERB = "(?:打开|运行|查看|查询|查(?:一下|一查|查)?|(?:给我)?看(?:看|一下)?)";
    private static final Pattern NAMED = Pattern.compile(POLITE + OPEN_VERB + "\\s*(?:(常用查询)\\s*[:：]?\\s*)?(.+?)[。！!？?]*$");
    private static final Pattern OPEN_LIST = Pattern.compile(POLITE + OPEN_VERB + "\\s*(?:我的)?常用查询[。！!？?]*$");
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} -]*");

    public SavedAgendaQuery {
        name = checkedName(name);
        Objects.requireNonNull(query);
    }

    public static String saveName(String instruction) {
        var match = SAVE_COMMAND.matcher(instruction.strip());
        return match.matches() ? checkedName(InstructionMemory.unquote(match.group(1))) : null;
    }

    public static boolean opensList(String instruction) { return OPEN_LIST.matcher(instruction.strip()).matches(); }

    static SavedAgendaQuery requested(String instruction, InstructionMemory memory) {
        var match = NAMED.matcher(instruction.strip());
        if (!match.matches()) return null;
        var name = InstructionMemory.unquote(match.group(2));
        var saved = memory.savedQuery(name);
        if (saved == null && match.group(1) != null) {
            throw new IllegalArgumentException(NOT_FOUND);
        }
        return saved;
    }

    static String key(String name) { return Intake.normalize(name).replaceAll(" +", " "); }

    private static String checkedName(String value) {
        String name = value.replaceAll("[\\p{Zs} ]+", " ").strip();
        if (!NAME.matcher(name).matches() || name.codePointCount(0, name.length()) > 24) {
            throw new IllegalArgumentException("查询名称需为 1 至 24 个字，可用字母、数字、汉字、空格和连字符。");
        }
        return name;
    }

    public String caption() { return name + "\n" + query.summary(); }

    public String replacement(SavedAgendaQuery previous) {
        return name + "\n\n原条件\n" + previous.query.summary() + "\n\n改为\n" + query.summary();
    }

    JSONObject json() throws Exception { return new JSONObject().put("name", name).put("query", query.json()); }

    static SavedAgendaQuery readPortable(String key, JSONObject encoded, boolean applicationIntents) throws Exception {
        var query = AgendaQuery.stored(encoded.getJSONObject("query").toString());
        var name = encoded.getString("name");
        if (query == null || !query.portableSavedQuery() || !applicationIntents && query.usesApplicationIntents() || !key(name).equals(key)) {
            throw new IllegalArgumentException("同步的常用查询范围无效。");
        }
        return new SavedAgendaQuery(name, query);
    }

    static List<SavedAgendaQuery> stored(JSONArray array) {
        var result = new ArrayList<SavedAgendaQuery>();
        if (array != null) for (int i = 0; i < Math.min(array.length(), LIMIT); i++) {
            try {
                var row = array.getJSONObject(i);
                var query = AgendaQuery.stored(row.getJSONObject("query").toString());
                if (query == null) continue;
                var entry = new SavedAgendaQuery(row.getString("name"), query);
                if (result.stream().noneMatch(prior -> key(prior.name).equals(key(entry.name)))) result.add(entry);
            } catch (Exception invalid) {
                // Skip a damaged entry while retaining other saved queries.
            }
        }
        return List.copyOf(result);
    }
}
