package app.easyddl.windows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;

public final class DesktopInboxRecoveryCases {
    public static void main(String[] args) throws Exception {
        damagedRecord();
        unreadableFile();
        System.out.println("PASS damaged inbox records are skipped, original preserved, and app still loads");
    }

    private static void damagedRecord() throws Exception {
        Path directory = Files.createTempDirectory("easyddl-inbox-damaged-");
        Path inbox = directory.resolve("inbox.properties");
        Files.writeString(inbox, baseProperties() + secondItem("BOGUS"), StandardCharsets.UTF_8);

        var loaded = new DesktopInbox(inbox, ZoneId.of("Asia/Shanghai"));

        check(loaded.item(1) != null && "可用事项".equals(loaded.item(1).title()), "the valid item survives a damaged sibling");
        check(loaded.item(2) == null, "the damaged item is skipped");
        var recovery = loaded.recovery();
        check(recovery != null, "damaged data is reported");
        check(recovery.skipped() == 1, "the damaged record is counted");
        check(!recovery.unreadable(), "a single damaged record is not treated as an unreadable file");
        check(Files.isRegularFile(recovery.backup()), "the original file is copied aside");
        check(Files.readString(recovery.backup(), StandardCharsets.UTF_8).contains("BOGUS"),
                "the preserved file still contains the damaged input");
        check(Files.isRegularFile(inbox), "a valid inbox remains in place");
    }

    private static void unreadableFile() throws Exception {
        Path directory = Files.createTempDirectory("easyddl-inbox-unreadable-");
        Path inbox = directory.resolve("inbox.properties");
        String malformed = "format=1\nbroken=\\uZZZZ\n";
        Files.writeString(inbox, malformed, StandardCharsets.UTF_8);

        var loaded = new DesktopInbox(inbox, ZoneId.of("Asia/Shanghai"));

        check(loaded.items().isEmpty(), "an unreadable file starts from an empty agenda");
        var recovery = loaded.recovery();
        check(recovery != null && recovery.unreadable(), "an unreadable file is reported as such");
        check(Files.isRegularFile(recovery.backup()), "the unreadable original is preserved");
        check(Files.readString(recovery.backup(), StandardCharsets.UTF_8).equals(malformed),
                "the preserved copy is byte-for-byte the original");
    }

    private static String baseProperties() {
        return "format=1\n"
                + "rule.sources=\n"
                + "rule.kinds=\n"
                + "rule.hours=2\n"
                + "rule.change=false\n"
                + "feeds=0\n"
                + "items=2\n"
                + "next=3\n"
                + "updates.sequence=0\n"
                + "i.0.id=1\n"
                + "i.0.kind=HOMEWORK\n"
                + "i.0.title=可用事项\n"
                + "i.0.identity=homework-1\n"
                + "i.0.updated=1700000000000\n"
                + "i.0.count=0\n";
    }

    private static String secondItem(String kind) {
        return "i.1.id=2\n"
                + "i.1.kind=" + kind + "\n"
                + "i.1.title=损坏事项\n"
                + "i.1.identity=homework-2\n"
                + "i.1.updated=1700000000000\n"
                + "i.1.count=0\n";
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
