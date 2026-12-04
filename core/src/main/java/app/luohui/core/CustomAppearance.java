package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public record CustomAppearance(int paper, int primary, int secondary) {
    private static final String FILE = "appearance-colors.txt";
    private static final Pattern HEX = Pattern.compile("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{3})(?![0-9a-zA-Z])");
    private static final Pattern ROLE = Pattern.compile("(底色|背景(?:色)?|主色|强调色|辅色|辅助色)(?:\\s|[:：=]|改为|改成|设为|调成|是|用)*(#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{3}))(?![0-9a-zA-Z])");
    private static final Pattern COMMAND = Pattern.compile("(?:把|将|请|帮我|可以|能不能|能否|我想|我希望|我想要|想要|试试|给我|给)|(?:改|换|调|设为|设置|使用|用|切换)");
    private static final Pattern COLORS = Pattern.compile("([红黄蓝绿紫黑白灰橙青粉棕]{1,2})(?:色系|配色|主题)");
    public static final List<String> LABELS = List.of("底色", "主色", "辅色");

    public static CustomAppearance from(PaperColors.Palette colors) {
        return new CustomAppearance(colors.paper(), colors.accent(), colors.selected());
    }

    public static CustomAppearance parse(String paper, String primary, String secondary) {
        return new CustomAppearance(parseColor(paper), parseColor(primary), parseColor(secondary));
    }

    public List<String> values() { return List.of(hex(paper), hex(primary), hex(secondary)); }

    public static String hex(int color) { return String.format(Locale.ROOT, "#%06X", color & 0xffffff); }

    private static int parseColor(String text) {
        String value = text.strip();
        if (!HEX.matcher(value).matches()) throw new IllegalArgumentException("颜色请填写 #RRGGBB 或 #RGB。");
        String digits = value.substring(1);
        if (digits.length() == 3) {
            digits = "" + digits.charAt(0) + digits.charAt(0) + digits.charAt(1) + digits.charAt(1) + digits.charAt(2) + digits.charAt(2);
        }
        return 0xff000000 | Integer.parseInt(digits, 16);
    }

    public static CustomAppearance read(Path directory) {
        try {
            var values = Files.readAllLines(directory.resolve(FILE), StandardCharsets.US_ASCII);
            return values.size() == 3 ? parse(values.get(0), values.get(1), values.get(2)) : null;
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        }
    }

    public void save(Path directory) throws IOException {
        Path temporary = Files.createTempFile(directory, "colors-", ".tmp");
        try {
            Files.write(temporary, values(), StandardCharsets.US_ASCII);
            try {
                Files.move(temporary, directory.resolve(FILE), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(temporary, directory.resolve(FILE), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static void clear(Path directory) throws IOException { Files.deleteIfExists(directory.resolve(FILE)); }

    public static boolean requested(String text) {
        return text != null && text.length() <= 250 && !text.contains("\n")
                && text.matches(".*(?:界面|外观|配色|主题|色系|底色|背景色|主色|辅色).*$")
                && !text.matches(".*(?:不要改|不用改|别改|不要换|不想换|怎么|如何|是什么|能不能改颜色).*")
                && COMMAND.matcher(text).find();
    }

    public CustomAppearance resolve(String text) {
        var roles = ROLE.matcher(text);
        int background = paper, accent = primary, support = secondary;
        if (roles.find()) {
            do {
                int value = parseColor(roles.group(2));
                switch (roles.group(1)) {
                    case "底色", "背景", "背景色" -> background = value;
                    case "主色", "强调色" -> accent = value;
                    default -> support = value;
                }
            } while (roles.find());
            return new CustomAppearance(background, accent, support);
        }
        var codes = HEX.matcher(text);
        if (codes.find()) {
            accent = parseColor(codes.group());
            support = codes.find() ? parseColor(codes.group()) : secondary;
            background = codes.find() ? parseColor(codes.group()) : paper;
            return new CustomAppearance(background, accent, support);
        }
        var names = COLORS.matcher(text);
        if (!names.find()) return null;
        String colors = names.group(1);
        accent = named(colors.charAt(0));
        support = colors.length() == 2 ? named(colors.charAt(1)) : accent;
        return new CustomAppearance(blend(paper, support, .08), accent, support);
    }

    public JSONObject request(String model, String text) throws Exception {
        var values = values();
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content",
                        "将 EasyDDL 用户的配色需求转换成三个 #RRGGBB 色值。只返回 JSON 对象，键为 paper（底色）、primary（主色）、secondary（辅色）。"
                        + "部分更改时保留其余颜色。只处理配色，若不是配色请求返回 {}。当前依次为 " + values))
                .put(new JSONObject().put("role", "user").put("content", text));
        return ModelRules.jsonRequest(model, messages, 240);
    }

    public static CustomAppearance reply(String text) throws Exception {
        var result = ModelRules.object(text);
        if (result.length() == 0) return null;
        return parse(result.getString("paper"), result.getString("primary"), result.getString("secondary"));
    }

    public boolean dark() { return foreground(paper) == 0xffffffff; }

    public PaperColors.Palette palette() {
        boolean dark = dark();
        var base = dark ? PaperColors.DARK : PaperColors.LIGHT;
        int ink = foreground(paper);
        int surface = readable(blend(paper, 0xffffffff, dark ? .055 : .34), paper, ink);
        int rail = readable(blend(paper, secondary, .10), paper, ink);
        int panel = readable(blend(paper, secondary, .16), paper, ink);
        int selected = readable(blend(paper, secondary, .24), paper, ink);
        int[] surfaces = {paper, surface, rail, panel, selected};
        int body = textOn(blend(ink, paper, .13), ink, surfaces, 4.5);
        int muted = textOn(blend(ink, paper, .34), ink, surfaces, 4.5);
        int focus = textOn(primary, ink, surfaces, 4.5);
        int futureOutline = textOn(0xff806500, ink, surfaces, 3);
        return new PaperColors.Palette(paper, surface, rail, panel, selected,
                blend(paper, ink, .18), blend(paper, ink, .46), base.past(), muted,
                ink, body, muted, primary, focus, foreground(primary),
                base.ochre(), base.green(), base.teal(), base.mauve(), base.urgentSurface(), base.urgentText(),
                base.urgentMark(), base.futureMark(), futureOutline, base.completedMark(), base.undatedMark());
    }

    private static int named(char name) {
        return switch (name) {
            case '红' -> 0xffd82e43;
            case '黄' -> 0xffffcc28;
            case '蓝' -> 0xff3267de;
            case '绿' -> 0xff2e9a56;
            case '紫' -> 0xff8754bf;
            case '黑' -> 0xff161616;
            case '白' -> 0xfffafafa;
            case '灰' -> 0xff858585;
            case '橙' -> 0xffed762f;
            case '青' -> 0xff238b94;
            case '粉' -> 0xffe65c96;
            default -> 0xff94654a;
        };
    }

    private static int readable(int color, int anchor, int ink) {
        for (int step = 0; step < 10; step++) {
            int candidate = blend(color, anchor, step / 10.0);
            if (contrast(candidate, ink) >= 4.5) return candidate;
        }
        return anchor;
    }

    private static int textOn(int start, int ink, int[] surfaces, double ratio) {
        for (int step = 0; step < 10; step++) {
            int color = blend(start, ink, step / 10.0);
            boolean readable = true;
            for (int surface : surfaces) {
                if (contrast(surface, color) < ratio) { readable = false; break; }
            }
            if (readable) return color;
        }
        return ink;
    }

    private static int foreground(int color) {
        return contrast(color, 0xff000000) >= contrast(color, 0xffffffff) ? 0xff000000 : 0xffffffff;
    }

    private static int blend(int first, int second, double mix) {
        int result = 0xff000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int a = first >> shift & 255;
            int b = second >> shift & 255;
            result |= (int) Math.round(a + (b - a) * mix) << shift;
        }
        return result;
    }

    static double contrast(int first, int second) {
        double a = luminance(first) + .05, b = luminance(second) + .05;
        return Math.max(a, b) / Math.min(a, b);
    }

    private static double luminance(int color) {
        return .2126 * linear(color >> 16 & 255) + .7152 * linear(color >> 8 & 255) + .0722 * linear(color & 255);
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }
}
