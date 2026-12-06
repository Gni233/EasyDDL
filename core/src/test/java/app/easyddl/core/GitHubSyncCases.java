package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class GitHubSyncCases {
    private static final String FILE = "qingsonghui.state";
    private static final String TITLE = "合成数据中的事项";
    private static final long FIRST = 1795000000000L;
    private static final UUID A = UUID.fromString("563e195e-f26b-4364-83a4-3145e34882d1");
    private static final UUID B = UUID.fromString("29913723-897b-4ca1-848b-344fbcf41250");
    private static final UUID ITEM = UUID.fromString("8ce86d15-caf1-40ab-9db8-bc3e051593b0");
    private static final String KEY = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);

    public static void main(String[] args) throws Exception {
        verify();
        System.out.println("PASS private GitHub repository binding, encrypted transfer, and competing updates");
    }

    public static void verify() throws Exception {
        var api = new FakeApi();
        var github = new GitHubSync(api);
        var binding = github.connect(null);
        require(api.creates == 1 && api.privateRepo && api.ownerId == binding.accountId()
                && api.id == binding.repositoryId() && binding.repository().equals("EasyDDL-sync"),
                "new repositories are private, belong to the authorized user and use the EasyDDL name");
        require(github.connect(null).equals(binding) && github.connect(binding).equals(binding) && api.creates == 1,
                "first and resumed connection reuse the same repository");
        var initial = SyncState.empty().edit(A, Map.of(ITEM, item(FIRST + 60000, false)), Set.of(), null);
        var received = github.exchange(binding, KEY, initial);
        require(received.sameRevision(initial) && api.writes == 1 && !new String(api.encrypted, StandardCharsets.UTF_8).contains(TITLE),
                "first upload creates only the sealed sync file");
        require(github.exchange(binding, KEY, SyncState.empty()).sameRevision(initial) && api.writes == 1,
                "a new device can restore without rewriting the repository");
        require(api.blobReads == 0, "matching inline contents require no second request");
        api.inconsistentInline = true;
        require(github.exchange(binding, KEY, SyncState.empty()).sameRevision(initial) && api.blobReads == 1 && api.writes == 1,
                "inconsistent inline contents recover from the exact blob revision without writing");
        api.corruptBlob = true;
        reject(() -> github.exchange(binding, KEY, initial));
        require(api.blobReads == 2 && api.writes == 1, "an invalid revision body still prevents writes");
        api.corruptBlob = false;
        api.inconsistentInline = false;

        var earlier = received.edit(A, Map.of(ITEM, item(FIRST + 200000, false)), Set.of(), null);
        api.competition = SyncEnvelope.seal(binding.workspace(), KEY, received.edit(B, Map.of(ITEM, item(FIRST + 60000, true)), Set.of(), null));
        api.raw = true;
        var unified = github.exchange(binding, KEY, earlier);
        require(api.writes == 3 && api.blobReads > 0 && unified.items().get(ITEM).completion().status() == SyncState.Status.DONE
                && unified.items().get(ITEM).deadline().time() == FIRST + 200000, "stale SHA forces a re-read and both edits survive");
        int writes = api.writes;
        int reads = api.metadataReads;
        api.userId++;
        reject(() -> github.exchange(binding, KEY, unified));
        require(api.metadataReads == reads && api.writes == writes, "different account cannot access the binding");
        api.userId = api.ownerId;
        api.privateRepo = false;
        reject(() -> github.exchange(binding, KEY, unified));
        api.privateRepo = true;
        api.id++;
        reject(() -> github.exchange(binding, KEY, unified));
        api.id--;
        api.corruptBlob = true;
        reject(() -> github.exchange(binding, KEY, unified));
        api.corruptBlob = false;
        reject(() -> github.exchange(binding, SyncEnvelope.newRecoveryKey(), unified));
        require(api.writes == writes, "wrong destination, content, or key prevents any write");
        api.rootDenied = true;
        api.missingFile = true;
        reject(() -> github.exchange(binding, KEY, unified));
        api.rootDenied = false;
        reject(() -> github.exchange(binding, KEY, unified));
        require(api.writes == writes, "unreadable file is not assumed missing");
        api.missingFile = false;
        api.name = "study-sync-renamed";
        api.replacedDefault = true;
        require(github.connect(binding).repository().equals(api.name), "canonical rename preserves numeric binding");
        require(github.exchange(binding, KEY, unified).sameRevision(unified) && api.writes == writes, "renamed bound repository is reused");
        api.renameOnLaterPage = true;
        var fresh = github.connect(null);
        require(fresh.repositoryId() == binding.repositoryId() && fresh.workspace().equals(binding.workspace())
                && api.creates == 1 && api.listLaterReads > 0, "a fresh device finds a renamed workspace on a later page even after name reuse");
        api.extraMarked = true;
        reject(() -> github.connect(null));
        require(github.connect(binding).equals(fresh) && api.creates == 1 && api.writes == writes,
                "new devices stop on ambiguous workspaces and an existing device keeps its verified ID");

        var legacy = new FakeApi();
        legacy.name = "qingsonghui-sync";
        legacy.exists = legacy.privateRepo = true;
        legacy.workspace = A;
        legacy.description = "Qingsonghui encrypted sync v1 " + legacy.workspace;
        var legacyGitHub = new GitHubSync(legacy);
        var oldBinding = new GitHubSync.Binding(legacy.ownerId, legacy.id, legacy.name, legacy.workspace);
        require(legacyGitHub.connect(null).equals(oldBinding) && legacyGitHub.connect(oldBinding).equals(oldBinding)
                && legacy.creates == 0, "both new and connected devices keep an existing repository with the old name");

        var rival = new FakeApi();
        rival.claimOnCreate = true;
        var afterRace = new GitHubSync(rival).connect(null);
        require(afterRace.workspace().equals(rival.workspace) && rival.creates == 1, "concurrent create locates the winning workspace");
        rival.description = "Another intentionally private project";
        reject(() -> new GitHubSync(rival).connect(null));
        require(rival.creates == 1 && rival.writes == 0, "unrelated same-name repository is left alone");

        var incomplete = new FakeApi();
        incomplete.renameOnLaterPage = true;
        incomplete.listLaterDenied = true;
        reject(() -> new GitHubSync(incomplete).connect(null));
        require(incomplete.listLaterReads == 1 && incomplete.creates == 0, "an unreadable later page never starts provisioning");
        incomplete.listLaterDenied = false;
        incomplete.repeatPage = true;
        reject(() -> new GitHubSync(incomplete).connect(null));
        require(incomplete.creates == 0, "repeated metadata pages cannot drive indefinite requests or creation");
        verifySignInAndRecovery(initial);
        verifyInstallationRequired();
        verifyReinstallResumesExistingWorkspace(initial);
    }

    private static void verifyInstallationRequired() throws Exception {
        var app = new GitHubAuthorization.App("fixture-client", "fixture-app");
        var credentials = new GitHubAuthorization(app, (path, fields) -> {
            throw new AssertionError("retained authorization must not involve a new device request");
        }, () -> FIRST, millis -> {});
        var credential = new GitHubAuthorization.Token("ghu_" + "a".repeat(32), refreshFixture("a"),
                FIRST + 28_800_000, FIRST + 15_897_600_000L);
        var api = new FakeApi();
        api.createDenied = true;
        api.installationStatus = 200;
        var repo = new GitHubSync(api);
        var vault = new MemoryVault();
        var session = new GitHubSyncSession(app, credentials, vault, token -> {
            require(token.equals(credential.access()), "reuse the original account token");
            return repo;
        }, () -> FIRST);
        session.authorize(credential);
        try {
            session.finishSetup();
            throw new AssertionError("missing installation must be distinguished");
        } catch (GitHubSync.AppInstallationRequired expected) { }
        require(session.status().phase() == GitHubSyncSession.Phase.INSTALL_APP && !session.status().hasRecoveryKey()
                && !session.status().repositoryCheckPending() && api.installationReads == 1
                && !api.exists && api.writes == 0, "installation prompt leaves the uncreated repository and credentials safe");
        var reopened = new GitHubSyncSession(app, credentials, vault, ignored -> repo, () -> FIRST);
        require(reopened.status().phase() == GitHubSyncSession.Phase.INSTALL_APP, "installation phase survives restart");

        api.installationTotal = 26;
        require(accessDenied(reopened::finishSetup) && reopened.status().phase() == GitHubSyncSession.Phase.FINISH_SETUP,
                "a partial installation list cannot prove the app is missing");
        api.installationTotal = 1;
        api.installationAccount = api.ownerId;
        require(accessDenied(reopened::finishSetup) && reopened.status().phase() == GitHubSyncSession.Phase.FINISH_SETUP,
                "an existing installation with denied repository access stays on the access-repair flow");
        api.createDenied = false;
        require(reopened.finishSetup().phase() == GitHubSyncSession.Phase.CONNECTED && reopened.status().hasRecoveryKey()
                && api.exists && api.privateRepo, "continue after authorized installation provisions the same private workspace");
    }

    private static void verifyReinstallResumesExistingWorkspace(SyncState initial) throws Exception {
        var app = new GitHubAuthorization.App("fixture-client", "fixture-app");
        var credentials = new GitHubAuthorization(app, (path, fields) -> {
            throw new AssertionError("reinstalling must not involve a new device request");
        }, () -> FIRST, millis -> {});
        var credential = new GitHubAuthorization.Token("ghu_" + "a".repeat(32), refreshFixture("a"),
                FIRST + 28_800_000, FIRST + 15_897_600_000L);
        var api = new FakeApi();
        var repo = new GitHubSync(api);
        java.util.function.Function<String, GitHubSync> originalAuthorization = token -> {
            require(token.equals(credential.access()), "retain the original account token after reinstallation");
            return repo;
        };
        var vault = new MemoryVault();
        var clock = new java.util.concurrent.atomic.AtomicLong(FIRST);
        var first = new GitHubSyncSession(app, credentials, vault, originalAuthorization, clock::get);
        first.authorize(credential);
        first.finishSetup();
        first.sync(new MemoryInbox(initial));
        String key = first.recoveryKey();
        byte[] originalCiphertext = api.encrypted.clone();
        var otherVault = new MemoryVault();
        var other = new GitHubSyncSession(app, credentials, otherVault, originalAuthorization, clock::get);
        other.authorize(credential);
        require(other.finishSetup().phase() == GitHubSyncSession.Phase.RECOVERY_KEY, "another device waits for the existing key");

        var changed = initial.edit(A, Map.of(ITEM, item(FIRST + 120_000, true)), Set.of(), null);
        var queued = new MemoryInbox(changed);
        api.installationStatus = 200;
        api.metadataHidden = true;
        require(installationRequired(() -> first.sync(queued)) && installationRequired(() -> other.restoreKey(key))
                && api.creates == 1 && api.writes == 1 && java.util.Arrays.equals(api.encrypted, originalCiphertext)
                && queued.applied == 0, "installation loss stops both synchronization and key verification without changing either inbox");
        var resumed = new GitHubSyncSession(app, credentials, vault, originalAuthorization, clock::get);
        var resumedOther = new GitHubSyncSession(app, credentials, otherVault, originalAuthorization, clock::get);
        require(resumed.status().phase() == GitHubSyncSession.Phase.INSTALL_APP && resumed.status().lastSuccess() == FIRST
                && resumed.recoveryKey().equals(key) && resumedOther.status().phase() == GitHubSyncSession.Phase.INSTALL_APP
                && !resumedOther.status().hasRecoveryKey(), "both devices retain their installation wait and existing recovery status on restart");
        int installationReads = api.installationReads;
        int prepared = queued.prepared;
        require(installationRequired(() -> resumed.sync(queued)) && installationRequired(() -> resumedOther.restoreKey(key))
                && api.installationReads == installationReads && queued.prepared == prepared,
                "pending reinstallation skips background probes and inbox preparation");

        api.installationTotal = 1;
        api.installationAccount = api.ownerId;
        api.metadataHidden = false;
        clock.incrementAndGet();
        require(resumed.finishSetup().phase() == GitHubSyncSession.Phase.CONNECTED
                && resumedOther.finishSetup().phase() == GitHubSyncSession.Phase.RECOVERY_KEY,
                "reinstalling reconnects the same private repository for both devices");
        resumed.sync(queued);
        resumedOther.restoreKey(key);
        var restored = new MemoryInbox(SyncState.empty());
        resumedOther.sync(restored);
        require(resumed.status().lastSuccess() == clock.get() && resumed.recoveryKey().equals(key) && api.creates == 1
                && api.writes == 2 && restored.state.sameRevision(changed), "queued edits reach the other device in the original encrypted workspace");
    }

    private static void verifySignInAndRecovery(SyncState initial) throws Exception {
        var app = new GitHubAuthorization.App("fixture-client-id", "fixture-sync");
        var clock = new java.util.concurrent.atomic.AtomicLong(FIRST);
        var pollTimes = new java.util.ArrayList<Long>();
        var rotations = new java.util.concurrent.atomic.AtomicInteger();
        var credentials = new GitHubAuthorization(app, (path, fields) -> {
            require(fields.get("client_id").equals(app.clientId()) && !fields.containsKey("client_secret"),
                    "device authorization and refresh use the public client only");
            try {
                if (path.equals("/login/device/code")) {
                    require(fields.get("scope").equals("offline_access"), "the authorization requests expiring credentials");
                    return new JSONObject().put("device_code", "test-device-code-is-opaque").put("user_code", "CODE-TEST")
                            .put("verification_uri", GitHubAuthorization.VERIFY.toString()).put("expires_in", 900).put("interval", 5);
                }
                require(path.equals("/login/oauth/access_token"), "credentials are submitted only to GitHub's endpoint");
                if (fields.get("grant_type").equals("refresh_token")) {
                    require(fields.get("refresh_token").equals(refreshFixture("a")), "rotation uses the saved refresh credential");
                    rotations.incrementAndGet();
                    return tokenFixture("b");
                }
                require(fields.get("device_code").equals("test-device-code-is-opaque")
                        && fields.get("grant_type").equals("urn:ietf:params:oauth:grant-type:device_code"), "polling sends the private device code");
                pollTimes.add(clock.get());
                return switch (pollTimes.size()) {
                    case 1, 4 -> throw new java.net.SocketTimeoutException("simulated connection timeout");
                    case 2 -> new JSONObject().put("error", "authorization_pending");
                    case 3 -> new JSONObject().put("error", "slow_down").put("interval", 12);
                    default -> tokenFixture("a");
                };
            } catch (org.json.JSONException malformed) { throw new IOException(malformed); }
        }, clock::get, clock::addAndGet);
        var challenge = credentials.begin();
        require(challenge.userCode().equals("CODE-TEST"), "the sign-in surface gets the user code");
        var token = credentials.await(challenge);
        require(pollTimes.equals(java.util.List.of(FIRST + 5000, FIRST + 15000, FIRST + 20000, FIRST + 32000, FIRST + 56000)),
                "device polling backs off after network timeouts, respects slow_down, and keeps the same authorization request");

        var api = new FakeApi();
        var repo = new GitHubSync(api);
        var primaryVault = new MemoryVault();
        var windows = new GitHubSyncSession(app, credentials, primaryVault, ignored -> repo, clock::get);
        require(windows.status().phase() == GitHubSyncSession.Phase.SIGN_IN, "fresh install waits for explicit login");
        require(windows.authorize(token).phase() == GitHubSyncSession.Phase.FINISH_SETUP && api.creates == 0,
                "accepting credentials binds the account before provisioning");
        require(windows.finishSetup().phase() == GitHubSyncSession.Phase.CONNECTED && api.creates == 1,
                "first device creates a private repository and its recovery key");
        String key = windows.recoveryKey();
        var first = new MemoryInbox(initial);
        windows.sync(first);
        require(api.writes == 1 && windows.status().lastSuccess() == clock.get(), "sync reaches the native inbox before recording success");

        var secondVault = new MemoryVault();
        var android = new GitHubSyncSession(app, credentials, secondVault, ignored -> repo, clock::get);
        api.name = "restored-after-rename";
        api.replacedDefault = true;
        android.authorize(token);
        require(android.finishSetup().phase() == GitHubSyncSession.Phase.RECOVERY_KEY && api.creates == 1,
                "second device detects the existing encrypted state and defers synchronization");
        var second = new MemoryInbox(SyncState.empty());
        reject(() -> android.sync(second));
        reject(() -> android.restoreKey(SyncEnvelope.newRecoveryKey()));
        require(second.state.items().isEmpty() && api.writes == 1 && !android.status().hasRecoveryKey(),
                "a wrong recovery key cannot change the inbox, repository, or saved credentials");
        api.missingFile = api.rootDenied = true;
        require(accessDenied(() -> android.restoreKey(key)) && android.status().repositoryAccessRequired()
                        && android.status().phase() == GitHubSyncSession.Phase.RECOVERY_KEY,
                "a device restoring an existing workspace can recover repository access before entering its key");
        api.missingFile = api.rootDenied = false;
        android.restoreKey(key);
        android.sync(second);
        require(second.state.sameRevision(first.state) && api.writes == 1 && !android.status().repositoryAccessRequired(),
                "the authenticated device clears the access warning and restores without a duplicate write");

        var raceApi = new FakeApi();
        var raceRepo = new GitHubSync(raceApi);
        var winner = new GitHubSyncSession(app, credentials, new MemoryVault(), ignored -> raceRepo, clock::get);
        var pending = new GitHubSyncSession(app, credentials, new MemoryVault(), ignored -> raceRepo, clock::get);
        winner.authorize(token);
        pending.authorize(token);
        raceApi.rootDenied = true;
        require(accessDenied(winner::finishSetup) && winner.status().phase() == GitHubSyncSession.Phase.FINISH_SETUP
                        && winner.status().repositoryCheckPending() && winner.status().repositoryAccessRequired() && raceApi.writes == 0,
                "a repository access failure remains a recoverable setup state");
        raceApi.rootDenied = false;
        winner.finishSetup();
        pending.finishSetup();
        require(!winner.recoveryKey().equals(pending.recoveryKey()), "two initial devices can generate independent keys");
        winner.sync(new MemoryInbox(initial));
        reject(() -> pending.sync(new MemoryInbox(SyncState.empty())));
        require(raceApi.creates == 1 && raceApi.writes == 1, "the losing key cannot replace the first device's ciphertext");
        pending.restoreKey(winner.recoveryKey());
        pending.sync(new MemoryInbox(SyncState.empty()));

        clock.set(token.expiresAt());
        var reopened = new GitHubSyncSession(app, credentials, primaryVault, ignored -> repo, clock::get);
        reopened.sync(first);
        require(rotations.get() == 1 && new JSONObject(primaryVault.value).getJSONObject("authorization").getString("refresh").equals(refreshFixture("b")),
                "refresh rotation is saved durably before sync proceeds");
        require(new JSONObject(primaryVault.value).getJSONObject("repository").getString("name").equals(api.name),
                "successful sync saves the verified current repository name after rename");
        reopened.disconnect();
        reject(() -> reopened.sync(first));
        api.userId++;
        reject(() -> reopened.authorize(token));
        require(reopened.status().phase() == GitHubSyncSession.Phase.SIGN_IN && reopened.recoveryKey().equals(key) && api.writes == 1,
                "disconnect stops further sync while preserving the recovery key and original account binding");

        verifyRepositoryAccessRecovery(app, credentials, token, initial);
        verifyInterruptedSetup(app, credentials, token, initial);
    }

    private static void verifyInterruptedSetup(GitHubAuthorization.App app, GitHubAuthorization credentials,
                                               GitHubAuthorization.Token token, SyncState initial) throws Exception {
        var api = new FakeApi();
        var repo = new GitHubSync(api);
        var vault = new MemoryVault();
        var first = new GitHubSyncSession(app, credentials, vault, ignored -> repo, () -> FIRST);
        first.authorize(token);
        api.stateReadUnavailable = true;
        reject(first::finishSetup);
        var checkpoint = new JSONObject(vault.value).getJSONObject("repository");
        require(api.creates == 1 && api.writes == 0 && checkpoint.getLong("id") == api.id
                        && checkpoint.getString("workspace").equals(api.workspace.toString()),
                "repository creation is recorded before the first content request can fail");

        var resumed = new GitHubSyncSession(app, credentials, vault, ignored -> repo, () -> FIRST);
        require(resumed.status().phase() == GitHubSyncSession.Phase.FINISH_SETUP && resumed.status().repositoryCheckPending()
                        && !resumed.status().hasRecoveryKey(), "reopening an interrupted probe continues setup without asking for a recovery key");
        reject(() -> resumed.restoreKey(KEY));
        resumed.disconnect();
        api.userId++;
        reject(() -> resumed.authorize(token));
        api.userId--;
        resumed.authorize(token);
        api.name = "renamed-during-setup";
        api.metadataHidden = true;
        require(accessDenied(resumed::finishSetup) && api.creates == 1 && api.writes == 0,
                "retrying after a rename and temporary loss of access cannot provision a second private repository");

        api.metadataHidden = api.stateReadUnavailable = false;
        api.replacedDefault = true;
        var other = new GitHubSyncSession(app, credentials, new MemoryVault(), ignored -> repo, () -> FIRST);
        other.authorize(token);
        other.finishSetup();
        other.sync(new MemoryInbox(initial));
        var decided = resumed.finishSetup();
        require(decided.phase() == GitHubSyncSession.Phase.RECOVERY_KEY && !decided.repositoryCheckPending()
                        && !decided.repositoryAccessRequired() && api.creates == 1 && api.writes == 1,
                "a resumed device recognizes the encrypted state added on another device and waits for its key");
        var encrypted = api.encrypted;
        api.encrypted = null;
        require(resumed.finishSetup().phase() == GitHubSyncSession.Phase.RECOVERY_KEY,
                "retrying setup for a known encrypted workspace cannot generate a different key if its file disappears");
        api.encrypted = encrypted;
        resumed.restoreKey(other.recoveryKey());
        var restored = new MemoryInbox(SyncState.empty());
        resumed.sync(restored);
        require(restored.state.sameRevision(initial) && api.creates == 1 && api.writes == 1,
                "the original key restores from the same repository after an interrupted initial probe");
    }

    private static void verifyRepositoryAccessRecovery(GitHubAuthorization.App app, GitHubAuthorization credentials,
                                                       GitHubAuthorization.Token token, SyncState initial) throws Exception {
        var api = new FakeApi();
        var repo = new GitHubSync(api);
        var vault = new MemoryVault();
        var clock = new java.util.concurrent.atomic.AtomicLong(FIRST);
        var session = new GitHubSyncSession(app, credentials, vault, ignored -> repo, clock::get);
        session.authorize(token);
        session.finishSetup();
        session.sync(new MemoryInbox(initial));
        String key = session.recoveryKey();
        var changed = initial.edit(A, Map.of(ITEM, item(FIRST + 120000, true)), Set.of(), null);
        var queued = new MemoryInbox(changed);
        clock.incrementAndGet();
        api.writeError = "You have exceeded a secondary rate limit.";
        require(!accessDenied(() -> session.sync(queued)) && !session.status().repositoryAccessRequired(),
                "a 403 for rate limits does not request new repository authorization");
        api.writeError = "Resource not accessible by integration";
        require(accessDenied(() -> session.sync(queued)) && session.status().repositoryAccessRequired(),
                "an explicit permission denial on a content write requires repository authorization");
        var restarted = new GitHubSyncSession(app, credentials, vault, ignored -> repo, clock::get);
        require(restarted.status().phase() == GitHubSyncSession.Phase.CONNECTED && restarted.status().repositoryAccessRequired()
                        && restarted.status().lastSuccess() == FIRST && restarted.recoveryKey().equals(key),
                "permission recovery survives restart alongside the same binding, key, and last successful exchange");
        api.metadataHidden = true;
        require(accessDenied(() -> restarted.sync(queued)) && api.writes == 1 && api.creates == 1,
                "a hidden private repository never triggers a new repository or a ciphertext overwrite");
        api.metadataHidden = false;
        api.writeError = null;
        restarted.sync(queued);
        require(!restarted.status().repositoryAccessRequired() && restarted.status().lastSuccess() == clock.get()
                        && restarted.recoveryKey().equals(key) && api.writes == 2 && api.creates == 1
                        && repo.exchange(repo.connect(null), key, SyncState.empty()).sameRevision(changed),
                "restored access uploads the queued edit into the original encrypted workspace");
    }

    private static String refreshFixture(String value) { return "ghr_" + value.repeat(32); }

    private static JSONObject tokenFixture(String value) throws org.json.JSONException {
        return new JSONObject().put("token_type", "bearer").put("access_token", "ghu_" + value.repeat(32))
                .put("refresh_token", refreshFixture(value)).put("expires_in", 28800).put("refresh_token_expires_in", 15897600);
    }

    private static final class MemoryVault implements GitHubSyncSession.Vault {
        String value;
        @Override public String read() { return value; }
        @Override public void write(String text) { value = text; }
    }

    private static final class MemoryInbox implements GitHubSyncSession.Inbox {
        SyncState state;
        int prepared, applied;

        MemoryInbox(SyncState state) { this.state = state; }
        @Override public SyncState prepare(UUID workspace) { prepared++; return state; }
        @Override public void apply(UUID workspace, SyncState incoming) { applied++; state = incoming; }
    }

    private static SyncState.Item item(long due, boolean done) {
        return new SyncState.Item(new SyncState.Summary(Intake.Kind.HOMEWORK, TITLE, FIRST),
                new SyncState.Deadline(due, null, false),
                new SyncState.Completion(done ? SyncState.Status.DONE : SyncState.Status.OPEN, done ? FIRST + 5000 : null), null);
    }

    private static final class FakeApi implements GitHubSync.Transport {
        final long ownerId = 23;
        long userId = ownerId, id = 8271;
        String name = "EasyDDL-sync", description = "";
        UUID workspace;
        int creates, writes, metadataReads, blobReads, listLaterReads, installationReads;
        int installationStatus = 503, installationTotal;
        long installationAccount;
        boolean exists, privateRepo, claimOnCreate, raw, inconsistentInline, corruptBlob, rootDenied, missingFile;
        boolean replacedDefault, renameOnLaterPage, listLaterDenied, repeatPage, extraMarked;
        boolean metadataHidden, stateReadUnavailable, createDenied;
        String writeError;
        byte[] encrypted, competition;

        @Override public GitHubSync.Reply request(String method, String path, String accept, byte[] body, int limit) throws IOException {
            try { return provide(method, path, accept, body); }
            catch (Exception invalid) { throw new IOException("fixture request failed", invalid); }
        }

        private GitHubSync.Reply provide(String method, String path, String accept, byte[] body) throws Exception {
            String base = "/repos/sample-owner/" + name;
            if (path.equals("/user") && method.equals("GET")) {
                return json(200, new JSONObject().put("id", userId).put("login", "sample-owner").put("type", "User"));
            }
            if (path.equals("/user/installations?per_page=25") && method.equals("GET")) {
                installationReads++;
                if (installationStatus != 200) return status(installationStatus);
                var installations = new JSONArray();
                if (installationAccount > 0) installations.put(new JSONObject().put("account", new JSONObject().put("id", installationAccount)));
                return json(200, new JSONObject().put("total_count", installationTotal).put("installations", installations));
            }
            if (path.startsWith("/user/repos?") && method.equals("GET")) {
                require(path.contains("affiliation=owner") && path.contains("per_page=25"), "lookup scopes metadata to owned repositories");
                boolean first = path.endsWith("&page=1");
                if (!first) listLaterReads++;
                if (!first && listLaterDenied) return status(403);
                var entries = new JSONArray();
                if (renameOnLaterPage && (first || repeatPage)) {
                    for (int pageEntry = 0; pageEntry < 25; pageEntry++) {
                        entries.put(new JSONObject().put("id", 101 + pageEntry).put("name", "other-sample-" + pageEntry));
                    }
                } else {
                    if (exists && !metadataHidden) entries.put(repository());
                    if (extraMarked) entries.put(repository().put("id", id + 2).put("name", "another-sync-copy"));
                }
                return new GitHubSync.Reply(200, entries.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (path.equals("/user/repos") && method.equals("POST")) {
                creates++;
                if (createDenied) return json(403, new JSONObject().put("message", "Resource not accessible by integration"));
                var fields = new JSONObject(new String(body, StandardCharsets.UTF_8));
                require(fields.getString("name").equals(name) && fields.getBoolean("private") && fields.getBoolean("auto_init"),
                        "first request provisions a private initialized repository");
                description = fields.getString("description");
                workspace = UUID.fromString(description.substring(description.lastIndexOf(' ') + 1));
                if (claimOnCreate) {
                    workspace = UUID.fromString("8587990a-92aa-4729-b82d-7d7065905b77");
                    description = "Qingsonghui encrypted sync v1 " + workspace;
                }
                exists = true;
                privateRepo = true;
                return claimOnCreate ? status(422) : json(201, repository());
            }
            if ((path.equals(base) || path.equals("/repos/sample-owner/EasyDDL-sync")) && method.equals("GET")) {
                metadataReads++;
                if (replacedDefault && !path.equals(base)) return json(200, repository().put("id", id + 17)
                        .put("name", "EasyDDL-sync").put("description", "Another private project using the previous name"));
                return exists && !metadataHidden ? json(200, repository()) : status(404);
            }
            if (path.equals(base + "/contents") && method.equals("GET")) {
                if (rootDenied) return status(404);
                var entries = new JSONArray().put(new JSONObject().put("name", "README.md"));
                if (encrypted != null) entries.put(new JSONObject().put("name", FILE));
                return json(200, new JSONObject().put("entries", entries));
            }
            if (path.equals(base + "/contents/" + FILE) && method.equals("GET")) {
                if (stateReadUnavailable) return status(503);
                if (encrypted == null || missingFile) return status(404);
                byte[] inline = inconsistentInline ? "unrelated content".getBytes(StandardCharsets.UTF_8) : encrypted;
                return json(200, new JSONObject().put("path", FILE).put("type", "file").put("size", encrypted.length)
                        .put("sha", hash(encrypted)).put("encoding", raw ? "none" : "base64")
                        .put("content", raw ? "" : Base64.getMimeEncoder().encodeToString(inline)));
            }
            if (encrypted != null && path.equals(base + "/git/blobs/" + hash(encrypted)) && method.equals("GET")) {
                blobReads++;
                require(accept.equals("application/vnd.github+json"), "the fallback uses the immutable blob revision");
                byte[] payload = encrypted.clone();
                if (corruptBlob) payload[payload.length - 1] ^= 1;
                return json(200, new JSONObject().put("size", encrypted.length).put("sha", hash(encrypted))
                        .put("encoding", "base64").put("content", Base64.getMimeEncoder().encodeToString(payload)));
            }
            if (path.equals(base + "/contents/" + FILE) && method.equals("PUT")) {
                if (writeError != null) return json(403, new JSONObject().put("message", writeError));
                writes++;
                var fields = new JSONObject(new String(body, StandardCharsets.UTF_8));
                if (competition != null) {
                    encrypted = competition;
                    competition = null;
                    return status(422);
                }
                boolean creation = encrypted == null;
                require(creation ? !fields.has("sha") : hash(encrypted).equals(fields.getString("sha")), "updates are conditional");
                encrypted = Base64.getDecoder().decode(fields.getString("content"));
                return json(creation ? 201 : 200, new JSONObject());
            }
            throw new AssertionError("Unexpected mock GitHub request: " + method + " " + path);
        }

        private JSONObject repository() throws Exception {
            return new JSONObject().put("id", id).put("name", name).put("description", description)
                    .put("private", privateRepo).put("visibility", privateRepo ? "private" : "public")
                    .put("owner", new JSONObject().put("id", ownerId).put("login", "sample-owner"));
        }
    }

    private static GitHubSync.Reply json(int code, JSONObject data) {
        return new GitHubSync.Reply(code, data.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static GitHubSync.Reply status(int code) { return new GitHubSync.Reply(code, new byte[0]); }

    private static String hash(byte[] value) throws Exception {
        var md = MessageDigest.getInstance("SHA-1");
        md.update(("blob " + value.length + "\0").getBytes(StandardCharsets.UTF_8));
        var result = new StringBuilder(40);
        for (byte part : md.digest(value)) result.append(String.format("%02x", part & 255));
        return result.toString();
    }

    private interface Attempt { void run() throws Exception; }

    private static void reject(Attempt attempt) throws Exception {
        try { attempt.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError("expected safe rejection");
    }

    private static boolean accessDenied(Attempt attempt) throws Exception {
        try { attempt.run(); }
        catch (GitHubSync.RepositoryAccessRequired expected) { return true; }
        catch (IOException other) { return false; }
        throw new AssertionError("expected sync to stop");
    }

    private static boolean installationRequired(Attempt attempt) throws Exception {
        try { attempt.run(); }
        catch (GitHubSync.AppInstallationRequired expected) { return true; }
        return false;
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }
}
