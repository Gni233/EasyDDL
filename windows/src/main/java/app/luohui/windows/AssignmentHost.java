package app.luohui.windows;

import java.awt.Canvas;
import java.io.IOException;
import java.nio.file.Path;

final class AssignmentHost {
    private AssignmentHost() {}

    static long window(Canvas canvas) {
        if (!canvas.isDisplayable() || !Library.AVAILABLE) return 0;
        try { return nativeWindow(canvas); }
        catch (UnsatisfiedLinkError unavailable) { return 0; }
    }

    private static native long nativeWindow(Canvas canvas);

    private static class Library {
        private static final boolean AVAILABLE = load();

        private static boolean load() {
            try {
                String override = System.getProperty("luohui.assignment.host");
                Path library = override == null ? WindowsBridge.program().resolveSibling("EasyDdlAssignmentHost.dll") : Path.of(override);
                System.load(Path.of(System.getProperty("java.home"), "bin", "jawt.dll").toString());
                System.load(library.toAbsolutePath().toString());
                return true;
            } catch (IOException | LinkageError | SecurityException unavailable) {
                return false;
            }
        }
    }
}
