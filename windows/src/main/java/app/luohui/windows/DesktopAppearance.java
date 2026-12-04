package app.luohui.windows;

import app.luohui.core.PaperColors;
import app.luohui.core.CustomAppearance;

import java.awt.Dialog;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

enum DesktopAppearance {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色"), LIME("黄绿色系");

    private static final String FILE = "appearance.preference";
    private static final AWTEventListener WINDOW_FRAME = event -> {
        if (event instanceof WindowEvent window && window.getID() == WindowEvent.WINDOW_OPENED) styleWindow(window.getWindow());
    };
    private static PaperColors.Palette windowPalette;
    private final String label;

    DesktopAppearance(String label) { this.label = label; }

    @Override public String toString() { return label; }

    static DesktopAppearance read(Path directory) {
        try {
            return valueOf(Files.readString(directory.resolve(FILE)).strip().toUpperCase(Locale.ROOT));
        } catch (IOException | IllegalArgumentException unavailable) {
            return SYSTEM;
        }
    }

    void save(Path directory) throws IOException {
        Path temporary = Files.createTempFile(directory, "appearance-", ".tmp");
        Path destination = directory.resolve(FILE);
        try {
            Files.writeString(temporary, name().toLowerCase(Locale.ROOT));
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            CustomAppearance.clear(directory);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    PaperColors.Palette palette() {
        if (this == LIME) return PaperColors.LIME;
        boolean dark = this == DARK || this == SYSTEM && systemUsesDarkApps();
        return dark ? PaperColors.DARK : PaperColors.LIGHT;
    }

    PaperColors.Palette palette(Path directory) {
        var custom = CustomAppearance.read(directory);
        return custom == null ? palette() : custom.palette();
    }

    static void installWindowTheme(PaperColors.Palette palette) {
        if (GraphicsEnvironment.isHeadless()) return;
        boolean watching = windowPalette != null;
        windowPalette = palette;
        if (!watching) {
            Toolkit.getDefaultToolkit().addAWTEventListener(WINDOW_FRAME, java.awt.AWTEvent.WINDOW_EVENT_MASK);
        }
        for (var window : Window.getWindows()) styleWindow(window);
    }

    private static void styleWindow(Window window) {
        if (!(window instanceof Frame || window instanceof Dialog)
                || Boolean.TRUE.equals(Toolkit.getDefaultToolkit().getDesktopProperty("win.highContrast.on"))) return;
        AssignmentHost.styleCaption(window, CustomAppearance.from(windowPalette).dark(), windowPalette.surface(), windowPalette.ink());
    }

    private static boolean systemUsesDarkApps() {
        String windows = System.getenv("SystemRoot");
        if (windows == null || !System.getProperty("os.name", "").startsWith("Windows")) return false;
        Process query = null;
        try {
            query = new ProcessBuilder(Path.of(windows, "System32", "reg.exe").toString(), "query",
                    "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                    "/v", "AppsUseLightTheme").redirectErrorStream(true).start();
            if (!query.waitFor(750, TimeUnit.MILLISECONDS) || query.exitValue() != 0) return false;
            return new String(query.getInputStream().readAllBytes(), StandardCharsets.US_ASCII)
                    .lines().anyMatch(line -> line.strip().split("\\s+").length == 3
                            && line.strip().matches("AppsUseLightTheme\\s+REG_DWORD\\s+0x0+"));
        } catch (IOException unavailable) {
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            if (query != null && query.isAlive()) query.destroyForcibly();
        }
    }
}
