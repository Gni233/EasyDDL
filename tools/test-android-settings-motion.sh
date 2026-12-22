#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
deps="${1:?Supply the Java dependency directory from tools/Test-Java.ps1}"
jars=("$deps"/*.jar)
classpath="$(IFS=:; echo "${jars[*]}")"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
compiler=(javac)
if ! command -v javac >/dev/null 2>&1; then
    compiler=(java -m jdk.compiler/com.sun.tools.javac.Main)
fi
find core/src/main/java -name '*.java' | sort > "$work/sources"
cat >"$work/SettingsMotionTest.java" <<'JAVA'
package app.easyddl.android;

import app.easyddl.core.CustomAppearance;
import app.easyddl.core.InterfaceStyle;
import app.easyddl.core.PaperColors;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import org.json.JSONObject;

public final class SettingsMotionTest {
    private static void require(boolean condition, String why) {
        if (!condition) throw new AssertionError(why);
    }

    private static void expectReadFailure(Path directory) throws Exception {
        try {
            SettingsMotion.save(directory, false);
            throw new AssertionError("an existing unreadable style must not be replaced");
        } catch (IOException expected) {
            // The Android dialog keeps the original file and reports that saving failed.
        }
    }

    public static void main(String[] args) throws Exception {
        var directory = Path.of(args[0]);
        require(InterfaceStyle.read(directory).motion(), "existing default follows system");
        var colors = CustomAppearance.parse("#F7F8FB", "#283348", "#12507F");
        var original = new InterfaceStyle(colors, 120, 110, 95, 800, true,
                "below", "list-right", 35, "right");
        original.save(directory);
        var loaded = InterfaceStyle.read(directory);
        require(original.equals(loaded), "custom style save and reload");
        Path file = directory.resolve("interface-style.json");
        var originalDocument = new JSONObject(Files.readString(file))
                .put("future", new JSONObject().put("layout", "wide"));
        originalDocument.getJSONObject("colors").put("futureColor", "#AABBCC");
        Files.writeString(file, originalDocument.toString());
        require(InterfaceStyle.read(directory).equals(original), "stored extensions preserve existing visible style");

        SettingsMotion.save(directory, false);
        var reloaded = InterfaceStyle.read(directory);
        require(!reloaded.motion(), "relaunch preserves reduced-motion choice");
        var saved = new JSONObject(Files.readString(file));
        require(saved.toString().contains("futureColor"), "the color extension survives");
        require(saved.similar(originalDocument.put("motion", false)), "only motion changes, including unknown fields");
        var unchanged = Files.readAllBytes(file);
        SettingsMotion.save(directory, false);
        require(Arrays.equals(unchanged, Files.readAllBytes(file)), "unchanged option leaves the file byte-for-byte alone");
        SettingsMotion.save(directory, true);
        require(InterfaceStyle.read(directory).equals(original), "round-trip preserves all visible settings");

        Path fresh = Files.createDirectory(directory.resolve("fresh"));
        SettingsMotion.save(fresh, true);
        require(Files.notExists(fresh.resolve("interface-style.json")), "unchanged default does not create a file");
        SettingsMotion.save(fresh, false);
        require(!InterfaceStyle.read(fresh).motion() && InterfaceStyle.read(fresh).colors() == null,
                "first opt-out creates a style without changing default colors");

        var fallback = InterfaceStyle.read(fresh);
        require(fallback.palette(PaperColors.LIGHT) == PaperColors.LIGHT
                && fallback.palette(PaperColors.DARK) == PaperColors.DARK,
                "saving motion does not select a palette or override system light/dark");
        require(reloaded.font(16) == original.font(16), "chosen font size survives motion save");

        Path legacy = Files.createDirectory(directory.resolve("legacy"));
        Files.writeString(legacy.resolve("appearance-colors.txt"), String.join("\n", colors.values()));
        SettingsMotion.save(legacy, false);
        require(colors.equals(InterfaceStyle.read(legacy).colors()), "valid legacy colors survive creating the style");

        Path bad = Files.createDirectory(directory.resolve("bad"));
        Path badFile = bad.resolve("interface-style.json");
        for (String broken : new String[]{"{", "{\"motion\":true} trailing", "{\"motion\":\"off\"}",
                "{\"colors\":{\"paper\":\"invalid\"}}", "{\"sources\":[]}"}) {
            Files.writeString(badFile, broken);
            byte[] bytes = Files.readAllBytes(badFile);
            expectReadFailure(bad);
            require(Arrays.equals(bytes, Files.readAllBytes(badFile)), "invalid styles survive byte for byte");
        }
        String embeddedNul = "{}" + (char) 0 + "trailing";
        Files.writeString(badFile, embeddedNul);
        expectReadFailure(bad);
        require(Files.readString(badFile).equals(embeddedNul), "raw NUL cannot masquerade as end of input");

        byte[] invalidUtf8 = {(byte) 0x7b, (byte) 0xff, (byte) 0x7d};
        Files.write(badFile, invalidUtf8);
        expectReadFailure(bad);
        require(Arrays.equals(invalidUtf8, Files.readAllBytes(badFile)), "invalid encoding is not silently repaired");

        Path blocked = Files.createDirectory(directory.resolve("blocked"));
        Path blockedEntry = Files.createDirectory(blocked.resolve("interface-style.json"));
        expectReadFailure(blocked);
        require(Files.isDirectory(blockedEntry), "an inaccessible-to-file-read entry is not treated as missing");

        Path protectedDir = Files.createDirectory(directory.resolve("unreadable"));
        Path protectedFile = protectedDir.resolve("interface-style.json");
        Files.writeString(protectedFile, "{}");
        if (Files.getFileStore(protectedFile).supportsFileAttributeView("posix")) {
            var permissions = Files.getPosixFilePermissions(protectedFile);
            try {
                Files.setPosixFilePermissions(protectedFile, PosixFilePermissions.fromString("---------"));
                if (!Files.isReadable(protectedFile)) {
                    expectReadFailure(protectedDir);
                    System.out.println("Verified POSIX unreadable file was refused.");
                } else System.out.println("POSIX denial not enforceable for this user; directory read failure verified.");
            } finally {
                Files.setPosixFilePermissions(protectedFile, permissions);
            }
        }
        require(Files.readString(protectedFile).equals("{}"), "unreadable file content stays intact");

        for (boolean preference : new boolean[]{false, true}) {
            for (boolean system : new boolean[]{false, true}) {
                require(SettingsMotion.enabled(preference, system) == (preference && system), "effective system gate");
                var status = SettingsMotion.status(preference, system);
                require(status.startsWith(preference ? SettingsMotion.FOLLOW_SYSTEM : SettingsMotion.REDUCE),
                        "show the app preference");
                require(SettingsMotion.savedStatus(preference, system).equals("已保存：" + status),
                        "save confirms the effective state rather than promising non-existent animations");
                if (preference && !system) require(status.contains("Android 已关闭动画"), "explain the system gate");
            }
        }
        System.out.println("Android Settings motion: legal and unknown settings preserved, bad/unreadable entries refused, system gates passed");
    }
}
JAVA
"${compiler[@]}" -source 17 -target 17 -cp "$classpath" -d "$work/classes" @"$work/sources" \
    app/src/main/java/app/easyddl/android/SettingsMotion.java "$work/SettingsMotionTest.java"
java -cp "$work/classes:$classpath" app.easyddl.android.SettingsMotionTest "$work"
