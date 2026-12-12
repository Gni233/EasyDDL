package app.easyddl.windows;

import java.nio.file.Files;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class ResidentCases {
    public static void main(String[] args) throws Exception {
        var directory = Files.createTempDirectory("activation");
        var signals = new LinkedBlockingQueue<String[]>();
        try (var owner = DesktopInstance.acquire(directory, false)) {
            require(owner != null, "initial launch");
            require(DesktopInstance.acquire(directory, true) == null, "background relaunch");
            require(!Files.exists(directory.resolve("activate.request")), "no focus theft on autostart");
            require(DesktopInstance.acquire(directory, false) == null, "request before frame");
            require(DesktopInstance.acquire(directory, false) == null, "coalesced request");
            owner.listen(signals::add);
            require(signals.poll(4, TimeUnit.SECONDS).length == 0, "startup request was lost");
            require(signals.poll(150, TimeUnit.MILLISECONDS) == null, "startup request repeated");
            require(DesktopInstance.acquire(directory, false) == null, "request with active frame");
            require(signals.poll(4, TimeUnit.SECONDS) != null, "watcher missed second request");
            var token = DesktopStandby.nonce();
            var pending = directory.resolve("pending");
            var request = directory.resolve("activate.request");
            var action = "--resident-answer " + token + " 2";
            Files.writeString(pending, action);
            Files.move(pending, request, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            require(java.util.Arrays.equals(action.split(" "), signals.poll(4, TimeUnit.SECONDS)),
                    "lost the card action while Java was starting");
            Files.writeString(pending, "x".repeat(512));
            Files.move(pending, request, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            require(signals.poll(4, TimeUnit.SECONDS).length == 0, "oversize request must only focus");
            require(DesktopInstance.acquire(directory, true) == null, "timer relaunch");
            require(signals.poll(150, TimeUnit.MILLISECONDS) == null, "timer stole focus");
            owner.stopListening();
            require(DesktopInstance.acquire(directory, false) == null, "lock held during handoff");
            require(signals.poll(150, TimeUnit.MILLISECONDS) == null && Files.exists(directory.resolve("activate.request")),
                    "previous owner consumed the next activation");
        }
        try (var next = DesktopInstance.acquire(directory, false)) {
            require(next != null, "lock not released on exit");
            next.listen(signals::add);
            require(signals.poll(4, TimeUnit.SECONDS) != null, "lost activation during transfer");
        }
        Files.delete(directory.resolve("instance.lock"));
        Files.delete(directory);
        require("交作业  明天".equals(ResidentTray.clean("\t交作业\n\t明天\0", 12)), "line protocol");
        require("交…".equals(ResidentTray.clean("交📚作业", 3)), "surrogate pair cut");
        require("明天".equals(ResidentTray.clean("明天", 2)), "unnecessary truncation");
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
