package app.easyddl.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public record CustomAppearance(int paper, int primary, int secondary) {
    private static final String FILE = "appearance-colors.txt";
    private static final Pattern HEX = Pattern.compile("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{3})(?![0-9a-zA-Z])");
    private static final Pattern COMMAND = Pattern.compile("把|将|请|帮我|能不能|能否|我想|我希望|试试|改|换|调|设为|使用|切换|放到|挪到|移到|隐藏|靠左|靠右");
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
            return readExisting(directory);
        } catch (IOException invalid) {
            return null;
        }
    }

    static CustomAppearance readExisting(Path directory) throws IOException {
        Path path = directory.resolve(FILE);
        try {
            var values = Files.readAllLines(path, StandardCharsets.US_ASCII);
            if (values.size() != 3) throw new IOException("无法读取已有配色。");
            return parse(values.get(0), values.get(1), values.get(2));
        } catch (NoSuchFileException missing) {
            if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) throw missing;
            return null;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("无法读取已有配色。", invalid);
        }
    }

    public static boolean requested(String text) {
        return text != null && text.length() <= 250 && !text.contains("\n")
                && text.matches(".*(?:界面|外观|配色|主题|色系|底色|背景色|主色|辅色|布局|时间轴|字号|圆角|底栏).*$")
                && !text.matches(".*(?:不要改|不用改|别改|不要换|不想换|怎么|如何|是什么).*")
                && COMMAND.matcher(text).find();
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
        int futureText = textOn(base.ochre(), ink, surfaces, 4.5);
        int completedText = textOn(base.green(), ink, surfaces, 4.5);
        int[] deadlineSurfaces = java.util.Arrays.copyOf(surfaces, surfaces.length + 1);
        deadlineSurfaces[surfaces.length] = base.urgentSurface();
        int urgentText = textOn(base.urgentText(), ink, deadlineSurfaces, 4.5);
        int urgentMark = textOn(base.urgentMark(), ink, deadlineSurfaces, 3);
        int completedMark = textOn(base.completedMark(), ink, surfaces, 3);
        int undatedMark = textOn(base.undatedMark(), ink, surfaces, 3);
        return new PaperColors.Palette(paper, surface, rail, panel, selected,
                blend(paper, ink, .18), blend(paper, ink, .46), base.past(), muted,
                ink, body, muted, primary, focus, foreground(primary),
                futureText, completedText, base.teal(), base.mauve(), base.urgentSurface(), urgentText,
                urgentMark, base.futureMark(), futureOutline, completedMark, undatedMark);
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
