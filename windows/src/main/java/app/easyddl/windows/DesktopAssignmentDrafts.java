package app.easyddl.windows;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Local summary drafts protected by the signed-in Windows account. */
final class DesktopAssignmentDrafts {
    private static final Object LOCK = new Object();
    private final Path directory;
    private final Path folder;

    DesktopAssignmentDrafts(Path directory) {
        this.directory = directory;
        folder = directory.resolve("assignment-drafts");
    }

    boolean exists(String key) { return Files.exists(file(key)); }

    boolean editorExists(String key) {
        // Match the filename in WindowsEditorDraftStore so an unopened history row needs no helper process.
        String name = Base64.getUrlEncoder().withoutPadding().encodeToString(digest(key)) + ".dpapi";
        return Files.exists(directory.resolve("assignment-editor-drafts").resolve(name));
    }

    AssignmentDraftForm.Draft read(String key) throws IOException, InterruptedException {
        return locked(() -> readLocked(key));
    }

    List<AssignmentDraftForm.Draft> readEditorDrafts(String key) throws IOException, InterruptedException {
        if (!editorExists(key)) return List.of();
        try {
            var saved = new JSONArray(WindowsBridge.readEditorDrafts(directory, key));
            var answers = new ArrayList<AssignmentDraftForm.Draft>();
            for (int index = 0; index < saved.length(); index++) {
                var answer = readAnswer(saved.getJSONObject(index));
                if (!answer.empty()) answers.add(answer);
            }
            return List.copyOf(answers);
        } catch (RuntimeException invalid) {
            throw new IOException("本机答题区草稿无法读取。", invalid);
        }
    }

    void save(String key, AssignmentDraftForm.Draft draft) throws IOException, InterruptedException {
        locked(() -> {
            if (draft.empty()) Files.deleteIfExists(file(key));
            else WindowsBridge.writeDraft(file(key), new JSONObject().put("work", key).put("text", draft.text())
                    .put("files", new JSONArray(draft.files())).toString());
            return null;
        });
    }

    boolean retire(String key, AssignmentDraftForm.Draft expected) throws IOException, InterruptedException {
        return locked(() -> expected.equals(readLocked(key)) && Files.deleteIfExists(file(key)));
    }

    private AssignmentDraftForm.Draft readLocked(String key) throws IOException, InterruptedException {
        Path file = file(key);
        if (Files.notExists(file)) return new AssignmentDraftForm.Draft("", List.of());
        try {
            var record = new JSONObject(WindowsBridge.readDraft(file));
            if (!key.equals(record.getString("work"))) throw new IOException("草稿与当前作业不匹配。");
            return readAnswer(record);
        } catch (RuntimeException invalid) {
            throw new IOException("本机作答草稿无法读取。", invalid);
        }
    }

    private static AssignmentDraftForm.Draft readAnswer(JSONObject record) throws IOException {
        var paths = record.getJSONArray("files");
        var files = new ArrayList<String>();
        for (int index = 0; index < paths.length(); index++) {
            var path = Path.of(paths.getString(index));
            if (!path.isAbsolute() || path.getFileName() == null) throw new IOException("草稿附件引用无效。");
            files.add(path.toString());
        }
        return new AssignmentDraftForm.Draft(record.getString("text"), files);
    }

    private Path file(String key) {
        return folder.resolve(HexFormat.of().formatHex(digest(key)) + ".dpapi");
    }

    private static byte[] digest(String key) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private interface Operation<T> { T run() throws IOException, InterruptedException; }

    private <T> T locked(Operation<T> operation) throws IOException, InterruptedException {
        synchronized (LOCK) {
            Files.createDirectories(folder);
            try (var channel = FileChannel.open(folder.resolve("drafts.lock"), CREATE, WRITE);
                 var ignored = channel.lock()) {
                return operation.run();
            }
        }
    }
}
