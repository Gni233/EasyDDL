package app.luohui.windows;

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
import java.util.HexFormat;
import java.util.List;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Local summary drafts protected by the signed-in Windows account. */
final class DesktopAssignmentDrafts {
    private static final Object LOCK = new Object();
    private final Path folder;

    DesktopAssignmentDrafts(Path directory) { folder = directory.resolve("assignment-drafts"); }

    boolean exists(String key) { return Files.exists(file(key)); }

    AssignmentDraftForm.Draft read(String key) throws IOException, InterruptedException {
        return locked(() -> readLocked(key));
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
            var paths = record.getJSONArray("files");
            var files = new ArrayList<String>();
            for (int i = 0; i < paths.length(); i++) {
                var path = Path.of(paths.getString(i));
                if (!path.isAbsolute() || path.getFileName() == null) throw new IOException("草稿附件引用无效。");
                files.add(path.toString());
            }
            return new AssignmentDraftForm.Draft(record.getString("text"), files);
        } catch (RuntimeException invalid) {
            throw new IOException("本机作答草稿无法读取。", invalid);
        }
    }

    private Path file(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return folder.resolve(HexFormat.of().formatHex(digest) + ".dpapi");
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
