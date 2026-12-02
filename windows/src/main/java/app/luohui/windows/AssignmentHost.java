package app.luohui.windows;

import java.awt.Canvas;
import java.io.IOException;
import java.nio.file.Path;

final class AssignmentHost {
    enum DesktopOwner { PORTABLE, ATTACHED, PEER_LOST }

    private AssignmentHost() {}

    static long window(Canvas canvas) {
        if (!canvas.isDisplayable() || !Library.AVAILABLE) return 0;
        try { return nativeWindow(canvas); }
        catch (UnsatisfiedLinkError unavailable) { return 0; }
    }

    private static native long nativeWindow(Canvas canvas);

    static DesktopOwner desktopOwner(Canvas canvas, boolean attach) {
        return desktopOwner(canvas, attach, true);
    }

    static void releaseDesktopOwner(Canvas canvas) {
        desktopOwner(canvas, false, false);
    }

    private static DesktopOwner desktopOwner(Canvas canvas, boolean attach, boolean showWhenDetached) {
        long handle = window(canvas);
        if (handle == 0) return DesktopOwner.PORTABLE;
        try {
            return switch (nativeDesktopOwner(handle, attach, showWhenDetached)) {
                case 1 -> DesktopOwner.ATTACHED;
                case 2 -> DesktopOwner.PEER_LOST;
                default -> DesktopOwner.PORTABLE;
            };
        } catch (UnsatisfiedLinkError unavailable) {
            return DesktopOwner.PORTABLE;
        }
    }

    private static native int nativeDesktopOwner(long handle, boolean attach, boolean showWhenDetached);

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
