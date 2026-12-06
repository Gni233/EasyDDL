package app.easyddl.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** Owns the durable authorization, repository binding, and first-device or recovery flow. */
public final class GitHubSyncSession {
    public enum Phase { SIGN_IN, INSTALL_APP, FINISH_SETUP, RECOVERY_KEY, CONNECTED }
    public record Status(Phase phase, long lastSuccess, boolean hasRecoveryKey, boolean repositoryAccessRequired,
                         boolean repositoryCheckPending) {
        public boolean hasSynced() { return phase == Phase.CONNECTED && lastSuccess > 0; }
    }

    public interface Vault {
        String read() throws IOException;
        void write(String text) throws IOException;
    }

    public interface Inbox {
        SyncState prepare(UUID workspace) throws Exception;
        default void verify(UUID workspace, SyncState incoming) throws IOException {}
        void apply(UUID workspace, SyncState incoming) throws Exception;
    }

    private record Saved(GitHubAuthorization.Token token, GitHubSync.Binding binding, String key, long lastSuccess,
                         boolean repositoryAccessRequired, boolean repositoryCheckPending, boolean appInstallationRequired) {
        Saved withToken(GitHubAuthorization.Token credential) {
            return new Saved(credential, binding, key, lastSuccess, repositoryAccessRequired, repositoryCheckPending, appInstallationRequired);
        }

        Saved withInstallationRequired(boolean required) {
            return new Saved(token, binding, key, lastSuccess, repositoryAccessRequired, repositoryCheckPending, required);
        }
    }

    private final GitHubAuthorization.App app;
    private final GitHubAuthorization authorization;
    private final Vault vault;
    private final Function<String, GitHubSync> remote;
    private final LongSupplier now;

    public GitHubSyncSession(GitHubAuthorization.App app, GitHubAuthorization authorization, Vault vault) {
        this(app, authorization, vault, GitHubSync::new, System::currentTimeMillis);
    }

    public GitHubSyncSession(GitHubAuthorization.App app, GitHubAuthorization authorization, Vault vault,
                             GitHubSync.Connections connections) {
        this(app, authorization, vault, token -> new GitHubSync(token, connections), System::currentTimeMillis);
    }

    GitHubSyncSession(GitHubAuthorization.App app, GitHubAuthorization authorization, Vault vault,
                      Function<String, GitHubSync> remote, LongSupplier now) {
        this.app = Objects.requireNonNull(app);
        this.authorization = Objects.requireNonNull(authorization);
        this.vault = Objects.requireNonNull(vault);
        this.remote = Objects.requireNonNull(remote);
        this.now = Objects.requireNonNull(now);
    }

    public synchronized Status status() throws IOException { return status(read()); }

    public synchronized Status authorize(GitHubAuthorization.Token credential) throws IOException {
        var saved = read();
        remote.apply(credential.access()).checkAccount(saved.binding);
        var authorized = saved.withToken(credential).withInstallationRequired(false);
        write(authorized);
        return status(authorized);
    }

    public synchronized Status finishSetup() throws IOException {
        var saved = current();
        try {
            var github = remote.apply(saved.token.access());
            var binding = github.connect(saved.binding);
            if (saved.binding == null) {
                saved = new Saved(saved.token, binding, null, saved.lastSuccess, false, true, false);
                write(saved);
            }
            var key = saved.key;
            if (saved.repositoryCheckPending && !github.hasState(binding)) key = SyncEnvelope.newRecoveryKey();
            var ready = new Saved(saved.token, binding, key, saved.lastSuccess,
                    !saved.repositoryCheckPending && saved.repositoryAccessRequired, false, false);
            write(ready);
            return status(ready);
        } catch (GitHubSync.SignInRequired expired) { throw signInAgain(saved); }
        catch (GitHubSync.AppInstallationRequired | GitHubSync.RepositoryAccessRequired unavailable) {
            throw rememberAccessFailure(saved, unavailable);
        }
    }

    public synchronized Status restoreKey(String recoveryKey) throws IOException {
        var saved = current();
        if (saved.appInstallationRequired) throw new GitHubSync.AppInstallationRequired();
        if (saved.binding == null || saved.repositoryCheckPending) throw new IOException("请先完成 GitHub 仓库连接。");
        String key = recoveryKey.strip();
        try {
            remote.apply(saved.token.access()).verifyRecoveryKey(saved.binding, key);
            var ready = new Saved(saved.token, saved.binding, key, saved.lastSuccess, false, false, false);
            write(ready);
            return status(ready);
        } catch (GitHubSync.SignInRequired expired) { throw signInAgain(saved); }
        catch (GitHubSync.AppInstallationRequired | GitHubSync.RepositoryAccessRequired unavailable) {
            throw rememberAccessFailure(saved, unavailable);
        }
    }

    public synchronized Status sync(Inbox inbox) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var saved = current();
        if (saved.appInstallationRequired) throw new GitHubSync.AppInstallationRequired();
        if (saved.key == null || saved.binding == null) throw new IOException("请先完成跨设备同步设置。");
        var workspace = saved.binding.workspace();
        var local = inbox.prepare(workspace);
        try {
            var synced = remote.apply(saved.token.access()).exchangeBound(saved.binding, saved.key, local,
                    incoming -> inbox.verify(workspace, incoming));
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            inbox.apply(workspace, synced.state());
            var checked = new Saved(saved.token, synced.binding(), saved.key, now.getAsLong(), false, false, false);
            write(checked);
            return status(checked);
        } catch (GitHubSync.SignInRequired expired) { throw signInAgain(saved); }
        catch (GitHubSync.AppInstallationRequired | GitHubSync.RepositoryAccessRequired unavailable) {
            throw rememberAccessFailure(saved, unavailable);
        }
    }

    public synchronized String recoveryKey() throws IOException {
        var saved = read();
        if (saved.key == null) throw new IOException("本机还没有恢复密钥。");
        return saved.key;
    }

    public synchronized Status disconnect() throws IOException {
        var saved = read();
        var disconnected = saved.withToken(null);
        write(disconnected);
        return status(disconnected);
    }

    private Saved current() throws IOException {
        var saved = read();
        if (saved.token == null) throw new GitHubSync.SignInRequired();
        if (saved.token.expiresAt() - now.getAsLong() > 120_000) return saved;
        try {
            var renewed = saved.withToken(authorization.refresh(saved.token));
            write(renewed);
            return renewed;
        } catch (GitHubSync.SignInRequired expired) { throw signInAgain(saved); }
    }

    private GitHubSync.SignInRequired signInAgain(Saved saved) throws IOException {
        write(saved.withToken(null));
        return new GitHubSync.SignInRequired();
    }

    private IOException rememberAccessFailure(Saved saved, IOException unavailable) throws IOException {
        boolean missing = unavailable instanceof GitHubSync.AppInstallationRequired;
        boolean denied = !missing && saved.binding != null;
        if (saved.appInstallationRequired != missing || saved.repositoryAccessRequired != denied) {
            write(new Saved(saved.token, saved.binding, saved.key, saved.lastSuccess, denied, saved.repositoryCheckPending, missing));
        }
        return unavailable;
    }

    private static Status status(Saved saved) {
        Phase phase = saved.token == null ? Phase.SIGN_IN : saved.appInstallationRequired ? Phase.INSTALL_APP
                : saved.binding == null || saved.repositoryCheckPending ? Phase.FINISH_SETUP
                : saved.key == null ? Phase.RECOVERY_KEY : Phase.CONNECTED;
        boolean checksEnabled = saved.token != null && !saved.appInstallationRequired;
        return new Status(phase, saved.lastSuccess, saved.key != null, checksEnabled && saved.repositoryAccessRequired,
                checksEnabled && saved.repositoryCheckPending);
    }

    private Saved read() throws IOException {
        String text = vault.read();
        if (text == null || text.isEmpty()) return new Saved(null, null, null, 0, false, false, false);
        try {
            var data = new JSONObject(text);
            if (data.getInt("version") != 1) throw new IllegalArgumentException();
            var link = data.optJSONObject("repository");
            var binding = link == null ? null : new GitHubSync.Binding(link.getLong("account"), link.getLong("id"), link.getString("name"),
                    UUID.fromString(link.getString("workspace")));
            var auth = data.optJSONObject("authorization");
            var token = auth == null || !app.clientId().equals(auth.getString("client")) ? null
                    : new GitHubAuthorization.Token(auth.getString("access"), auth.getString("refresh"),
                        auth.getLong("expires"), auth.getLong("refreshExpires"));
            String key = data.has("key") ? data.getString("key") : null;
            return new Saved(token, binding, key, data.getLong("lastSuccess"),
                    binding != null && data.optBoolean("repositoryAccessRequired"),
                    binding != null && key == null && data.optBoolean("repositoryCheckPending"),
                    data.optBoolean("appInstallationRequired"));
        } catch (JSONException | IllegalArgumentException invalid) {
            throw new IOException("无法读取本机的同步设置。");
        }
    }

    private void write(Saved saved) throws IOException {
        try {
            var data = new JSONObject().put("version", 1).put("lastSuccess", saved.lastSuccess);
            var binding = saved.binding;
            if (binding != null) data.put("repository", new JSONObject().put("account", binding.accountId())
                    .put("id", binding.repositoryId()).put("name", binding.repository()).put("workspace", binding.workspace().toString()));
            var token = saved.token;
            if (token != null) data.put("authorization", new JSONObject().put("client", app.clientId()).put("access", token.access())
                    .put("refresh", token.refresh()).put("expires", token.expiresAt()).put("refreshExpires", token.refreshExpiresAt()));
            if (saved.key != null) data.put("key", saved.key);
            if (saved.repositoryAccessRequired) data.put("repositoryAccessRequired", true);
            if (saved.repositoryCheckPending) data.put("repositoryCheckPending", true);
            if (saved.appInstallationRequired) data.put("appInstallationRequired", true);
            vault.write(data.toString());
        } catch (JSONException invalid) { throw new IOException("无法保存本机的同步设置。"); }
    }
}
