package app.easyddl.core;

import app.easyddl.core.harness.Proposal;
import app.easyddl.core.harness.Tool;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;

/** The native views interpret this document. A model can propose one, and the UI owns saving it. */
public record InterfaceStyle(CustomAppearance colors, int text, int spacing, int corners, int width,
                             boolean motion, String timeline, String panes, int listShare, String dock) {
    private static final String FILE = "interface-style.json";
    private static final String TOOL = "compose_interface";
    private static final List<String> TIMELINES = List.of("above", "below", "hidden");
    private static final List<String> PANES = List.of("list-left", "list-right", "list-top", "list-bottom");
    private static final List<String> DOCKS = List.of("left", "center", "right");
    public static final InterfaceStyle DEFAULT = new InterfaceStyle(null, 100, 100, 100, 0, true,
            "above", "list-left", 25, "center");

    public float font(float size) { return size * text / 100; }
    public int gap(int size) { return Math.round(size * spacing / 100f); }
    public float radius(int size) { return size * corners / 100f; }
    public int readingWidth(int fallback) { return width == 0 ? fallback : width; }
    public boolean stacked() { return panes.endsWith("top") || panes.endsWith("bottom"); }
    public boolean listFirst() { return "list-top".equals(panes) || "list-left".equals(panes); }

    /** Normalized coordinates for an appearance sample shown before the user applies it. */
    public record Block(String role, float x, float y, float width, float height) {}

    public List<Block> sample(boolean desktop) {
        var blocks = new java.util.ArrayList<Block>();
        float y = "above".equals(timeline) ? .25f : .07f;
        float height = "hidden".equals(timeline) ? .72f : .54f;
        if (!"hidden".equals(timeline))
            blocks.add(new Block("时间轴", .04f, "above".equals(timeline) ? .07f : .65f, .92f, .14f));
        if (!desktop) blocks.add(new Block("事项", .04f, y, .92f, height));
        else {
            boolean vertical = stacked();
            float space = vertical ? height : .92f;
            float list = (space - .03f) * listShare / 100;
            float detail = space - .03f - list;
            float listOffset = listFirst() ? 0 : detail + .03f;
            float detailOffset = listFirst() ? list + .03f : 0;
            blocks.add(new Block("事项列表", .04f + (vertical ? 0 : listOffset), y + (vertical ? listOffset : 0),
                    vertical ? .92f : list, vertical ? list : height));
            blocks.add(new Block("事项详情", .04f + (vertical ? 0 : detailOffset), y + (vertical ? detailOffset : 0),
                    vertical ? .92f : detail, vertical ? detail : height));
        }
        float dockX = !desktop || "center".equals(dock) ? .34f : "left".equals(dock) ? .04f : .64f;
        blocks.add(new Block("导航", dockX, .83f, .32f, .12f));
        return List.copyOf(blocks);
    }

    public PaperColors.Palette palette(PaperColors.Palette fallback) {
        return colors == null ? fallback : colors.palette();
    }

    public InterfaceStyle withColors(CustomAppearance replacement) {
        return new InterfaceStyle(replacement, text, spacing, corners, width, motion, timeline, panes, listShare, dock);
    }

    public static InterfaceStyle read(Path directory) {
        try {
            var source = new String(Files.readAllBytes(directory.resolve(FILE)), StandardCharsets.UTF_8);
            return decode(new JSONObject(source), DEFAULT, PaperColors.LIGHT, true);
        } catch (IOException | JSONException | IllegalArgumentException ignored) {
            return DEFAULT.withColors(CustomAppearance.read(directory));
        }
    }

    public void save(Path directory) throws IOException {
        var temporary = Files.createTempFile(directory, "interface-style-", ".tmp");
        var destination = directory.resolve(FILE);
        try {
            Files.write(temporary, json(true).toString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (JSONException invalid) {
            throw new IOException("无法保存外观。", invalid);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public JSONObject context(PaperColors.Palette base, boolean desktop) throws JSONException {
        return json(desktop).put("colors", colorValues(colors == null ? CustomAppearance.from(base) : colors));
    }

    private JSONObject json(boolean desktop) throws JSONException {
        var result = new JSONObject().put("text", text).put("spacing", spacing).put("corners", corners)
                .put("width", width).put("motion", motion).put("timeline", timeline);
        if (desktop) result.put("panes", panes).put("listShare", listShare).put("dock", dock);
        if (colors != null) result.put("colors", colorValues(colors));
        return result;
    }

    private static JSONObject colorValues(CustomAppearance colors) throws JSONException {
        var hex = colors.values();
        return new JSONObject().put("paper", hex.get(0)).put("primary", hex.get(1)).put("secondary", hex.get(2));
    }

    public record Change(InterfaceStyle before, InterfaceStyle after, boolean desktop) implements AgendaAction {
        @Override public Intake.Kind kind() { return null; }

        public boolean changed() { return !before.equals(after); }

        public String preview() {
            var lines = new java.util.ArrayList<String>();
            if (!Objects.equals(before.colors, after.colors)) lines.add(after.colors == null ? "配色 · 跟随设置"
                    : "底色、主色、辅色 · " + String.join(" / ", after.colors.values()));
            if (before.text != after.text) lines.add("字号 · " + after.text + "%");
            if (before.spacing != after.spacing) lines.add("间距 · " + after.spacing + "%");
            if (before.corners != after.corners) lines.add("圆角 · " + after.corners + "%");
            if (before.width != after.width) lines.add("阅读列宽 · " + (after.width == 0 ? "自动" : after.width));
            if (before.motion != after.motion) lines.add("过渡动效 · " + (after.motion ? "跟随系统" : "减少"));
            if (!before.timeline.equals(after.timeline)) lines.add("时间轴 · " + switch (after.timeline) {
                case "below" -> "列表下方";
                case "hidden" -> "隐藏";
                default -> "列表上方";
            });
            if (desktop && !before.panes.equals(after.panes)) lines.add("事项布局 · " + switch (after.panes) {
                case "list-right" -> "详情在左，列表在右";
                case "list-top" -> "列表在上，详情在下";
                case "list-bottom" -> "详情在上，列表在下";
                default -> "列表在左，详情在右";
            });
            if (desktop && before.listShare != after.listShare) lines.add("列表初始占比 · " + after.listShare + "%");
            if (desktop && !before.dock.equals(after.dock)) lines.add("悬浮底栏 · " + switch (after.dock) {
                case "left" -> "靠左";
                case "right" -> "靠右";
                default -> "居中";
            });
            return String.join("\n", lines);
        }
    }

    public static Tool tool(Path directory, PaperColors.Palette base) {
        return tool(directory, base, null);
    }

    /** With the user's own instruction, an appearance proposal requires an explicit restyle request. */
    public static Tool tool(Path directory, PaperColors.Palette base, String instruction) {
        return new Tool(TOOL, "根据用户描述自行组合 EasyDDL 的界面结构和样式，生成需要用户确认的预览。"
                + "可以一次修改多个字段。只提交需要变化的字段，颜色可自行设计。", parameters(true), Tool.Mode.PROPOSE, args -> {
            if (instruction != null && !CustomAppearance.requested(instruction)) {
                throw new IllegalArgumentException("请由用户明确要求调整界面或外观。");
            }
            var change = propose(args, read(directory), base, true);
            if (!change.changed()) throw new IllegalArgumentException("外观和当前设置相同。");
            return Tool.Outcome.propose(new JSONObject(), new Proposal(TOOL, "预览外观调整", args, null, change));
        });
    }

    public static JSONObject parameters(boolean desktop) {
        try {
            var colors = new JSONObject().put("paper", color("页面底色"))
                    .put("primary", color("主色与强调色")).put("secondary", color("辅色与层级底色"));
            var fields = new JSONObject().put("colors", object(colors))
                    .put("text", integer("整体字号百分比，默认 100", 90, 120))
                    .put("spacing", integer("模块内外间距百分比，默认 100", 75, 130))
                    .put("corners", integer("组件圆角百分比，0 为直角，默认 100", 0, 150))
                    .put("width", integer("详情与对话阅读列的最大宽度，0 表示自动，其余只接受 420 到 1200", 0, 1200))
                    .put("motion", new JSONObject().put("type", "boolean").put("description", "保留过渡动效，仍尊重系统偏好"))
                    .put("timeline", choices("事项页面时间轴相对列表的位置，或隐藏", TIMELINES));
            if (desktop) {
                fields.put("panes", choices("列表与详情的相对方向，可上下分栏或交换左右", PANES))
                        .put("listShare", integer("事项列表占分栏总空间的初始百分比，默认 25", 18, 50))
                        .put("dock", choices("悬浮底栏的水平对齐", DOCKS));
            }
            return object(fields);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static Change propose(JSONObject args, InterfaceStyle before, PaperColors.Palette base, boolean desktop)
            throws JSONException {
        if (args.length() == 0) throw new IllegalArgumentException("外观方案没有包含调整。");
        return new Change(before, decode(args, before, base, desktop), desktop);
    }

    private static InterfaceStyle decode(JSONObject args, InterfaceStyle before, PaperColors.Palette base, boolean desktop)
            throws JSONException {
        validateKeys(args, parameters(desktop).getJSONObject("properties"));
        var colors = before.colors;
        if (args.has("colors")) {
            var change = args.getJSONObject("colors");
            validateKeys(change, parameters(desktop).getJSONObject("properties").getJSONObject("colors").getJSONObject("properties"));
            if (change.length() == 0) throw new IllegalArgumentException("请提供至少一个配色值。");
            var values = (colors == null ? CustomAppearance.from(base) : colors).values();
            colors = CustomAppearance.parse(value(change, "paper", values.get(0)), value(change, "primary", values.get(1)),
                    value(change, "secondary", values.get(2)));
        }
        int width = number(args, "width", before.width, 0, 1200);
        if (width != 0 && width < 420) throw new IllegalArgumentException("阅读列宽应为自动或 420–1200。");
        return new InterfaceStyle(colors, number(args, "text", before.text, 90, 120),
                number(args, "spacing", before.spacing, 75, 130), number(args, "corners", before.corners, 0, 150), width,
                enabled(args, before.motion), choice(args, "timeline", before.timeline, TIMELINES),
                choice(args, "panes", before.panes, PANES), number(args, "listShare", before.listShare, 18, 50),
                choice(args, "dock", before.dock, DOCKS));
    }

    private static void validateKeys(JSONObject args, JSONObject fields) {
        var keys = args.keys();
        while (keys.hasNext()) {
            var key = keys.next();
            if (!fields.has(key)) throw new IllegalArgumentException("无法识别外观属性 " + key + "。");
        }
    }

    private static String value(JSONObject args, String name, String fallback) throws JSONException {
        if (!args.has(name)) return fallback;
        if (args.get(name) instanceof String value) return value;
        throw new IllegalArgumentException(name + " 需要文字值。");
    }

    private static String choice(JSONObject args, String name, String fallback, List<String> choices) throws JSONException {
        String value = value(args, name, fallback);
        if (!choices.contains(value)) throw new IllegalArgumentException(name + " 值不受支持。");
        return value;
    }

    private static int number(JSONObject args, String name, int fallback, int min, int max) throws JSONException {
        if (!args.has(name)) return fallback;
        if (args.get(name) instanceof Number number && number.doubleValue() == number.intValue()
                && number.intValue() >= min && number.intValue() <= max) return number.intValue();
        throw new IllegalArgumentException(name + " 需要 " + min + "–" + max + " 内的整数。");
    }

    private static boolean enabled(JSONObject args, boolean fallback) throws JSONException {
        if (!args.has("motion")) return fallback;
        if (args.get("motion") instanceof Boolean value) return value;
        throw new IllegalArgumentException("motion 需要布尔值。");
    }

    private static JSONObject object(JSONObject fields) throws JSONException {
        return new JSONObject().put("type", "object").put("additionalProperties", false).put("properties", fields);
    }

    private static JSONObject integer(String description, int min, int max) throws JSONException {
        return new JSONObject().put("type", "integer").put("minimum", min).put("maximum", max).put("description", description);
    }

    private static JSONObject choices(String description, List<String> values) throws JSONException {
        return new JSONObject().put("type", "string").put("enum", new JSONArray(values)).put("description", description);
    }

    private static JSONObject color(String description) throws JSONException {
        return new JSONObject().put("type", "string").put("description", description + "，任意 #RRGGBB 或 #RGB");
    }
}
