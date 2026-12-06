package app.easyddl.core;

import java.io.IOException;
import java.util.Objects;
import java.util.UUID;

/** Exchanges encrypted state with an already bound repository using conditional writes. */
public final class SyncExchange {
    private static final int ATTEMPTS = 4;

    public record Head(String revision, byte[] ciphertext) {
        public Head {
            if (revision.isBlank() || ciphertext.length > SyncEnvelope.MAX_BYTES) throw new IllegalArgumentException("Invalid sync head");
            ciphertext = ciphertext.clone();
        }

        @Override public byte[] ciphertext() { return ciphertext.clone(); }
    }

    public interface Repository {
        /** Null means the sync file is absent from the verified repository. Authorization and other failures throw. */
        Head read() throws IOException;

        /** A null revision means create only. Return false only when another writer changed the file. */
        boolean put(String expectedRevision, byte[] ciphertext) throws IOException;
    }

    @FunctionalInterface public interface Validation {
        void check(SyncState candidate) throws IOException;
    }

    private SyncExchange() {}

    public static SyncState exchange(UUID workspace, String recoveryKey, SyncState local, Repository repository) throws IOException {
        return exchange(workspace, recoveryKey, local, repository, ignored -> {});
    }

    static SyncState exchange(UUID workspace, String recoveryKey, SyncState local, Repository repository,
                              Validation validation) throws IOException {
        Objects.requireNonNull(local);
        var combined = local;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            var head = repository.read();
            SyncState remote = null;
            if (head != null) {
                remote = SyncEnvelope.open(workspace, recoveryKey, head.ciphertext());
                try { combined = combined.merge(remote); }
                catch (IllegalArgumentException invalid) { throw new IOException("同步版本冲突，已有数据保留。", invalid); }
            }
            validation.check(combined);
            if (remote != null && combined.sameRevision(remote)) return combined;
            byte[] encrypted = SyncEnvelope.seal(workspace, recoveryKey, combined);
            if (repository.put(head == null ? null : head.revision(), encrypted)) return combined;
        }
        throw new IOException("同步文件仍在其他设备更新，稍后重试。");
    }
}
