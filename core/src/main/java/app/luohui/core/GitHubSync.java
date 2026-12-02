package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Objects;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;

/** GitHub transport for a dedicated private synchronization repository. */
public final class GitHubSync {
    private static final URI API = URI.create("https://api.github.com");
    private static final String API_VERSION = "2026-03-10";
    private static final String REPOSITORY = "qingsonghui-sync";
    private static final String MARKER = "Qingsonghui encrypted sync v1 ";
    private static final String FILE = "qingsonghui.state";
    private static final String JSON = "application/vnd.github+json";
    private static final String CONTENT = "application/vnd.github.object+json";
    private static final int MAX_METADATA = 96 * 1024;
    private static final int MAX_ERROR = 4096;
    private static final int REPOS_PER_PAGE = 25;
    private static final int MAX_REPO_PAGE = 512 * 1024;
    private static final int MAX_CONTENT_JSON = SyncEnvelope.MAX_BYTES * 2;

    public record Binding(long accountId, long repositoryId, String repository, UUID workspace) {
        public Binding {
            if (accountId <= 0 || repositoryId <= 0 || !validRepositoryName(repository)) {
                throw new IllegalArgumentException("无效的同步仓库绑定。");
            }
            Objects.requireNonNull(workspace);
        }
    }

    private record Account(long id, String login) {}
    private record RepositoryData(Binding binding, String account) {
        String path() { return "/repos/" + account + "/" + binding.repository; }
    }

    record Reply(int status, byte[] body) {
        JSONObject json() throws IOException {
            try { return new JSONObject(new String(body, StandardCharsets.UTF_8)); }
            catch (JSONException invalid) { throw new IOException("GitHub 返回了无法读取的数据。", invalid); }
        }
    }

    @FunctionalInterface
    interface Transport {
        Reply request(String verb, String path, String accept, byte[] body, int limit) throws IOException;
    }

    @FunctionalInterface public interface Connections {
        HttpsURLConnection open(URI address) throws IOException;
    }

    private final Transport transport;

    public GitHubSync(String accessToken) {
        this(accessToken, GitHubSync::openDefault);
    }

    public GitHubSync(String accessToken, Connections connections) {
        if (!validToken(accessToken)) {
            throw new IllegalArgumentException("GitHub 授权凭据无效。");
        }
        Objects.requireNonNull(connections);
        transport = (verb, path, accept, body, limit) -> request(connections, accessToken, verb, path, accept, body, limit);
    }

    GitHubSync(Transport transport) { this.transport = Objects.requireNonNull(transport); }

    static boolean validToken(String token) { return token != null && token.matches("ghu_[A-Za-z0-9_]{20,252}"); }

    static HttpsURLConnection openDefault(URI address) throws IOException {
        return (HttpsURLConnection) address.toURL().openConnection();
    }

    public static final class SignInRequired extends IOException {
        public SignInRequired() { super("GitHub 授权已失效，请重新连接。"); }
    }

    public static final class RepositoryAccessRequired extends IOException {
        public static final String MESSAGE = "暂时无法访问同步仓库，请检查仓库状态和EasyDDL的 GitHub 仓库授权。";

        public RepositoryAccessRequired() { super(MESSAGE); }
    }

    public static final class AppInstallationRequired extends IOException {
        public static final String MESSAGE = "安装后返回EasyDDL继续连接。";

        AppInstallationRequired() { super(MESSAGE); }
    }

    /** Creates the private repository on first connection, or locates an existing binding. */
    public Binding connect(Binding saved) throws IOException {
        var account = account();
        try {
            return saved == null ? locateOrCreate(account).binding : verify(account, saved).binding;
        } catch (RepositoryAccessRequired denied) {
            throw installationOrAccessFailure(account, denied);
        }
    }

    private IOException installationOrAccessFailure(Account account, RepositoryAccessRequired denied) {
        return installationMissing(account) ? new AppInstallationRequired() : denied;
    }

    private boolean installationMissing(Account account) {
        try {
            var response = send("GET", "/user/installations?per_page=" + REPOS_PER_PAGE, JSON, null, MAX_REPO_PAGE);
            if (response.status != 200) return false;
            var data = response.json();
            var installations = data.getJSONArray("installations");
            if (data.getInt("total_count") != installations.length() || installations.length() > REPOS_PER_PAGE) return false;
            for (int i = 0; i < installations.length(); i++) {
                long accountId = installations.getJSONObject(i).getJSONObject("account").getLong("id");
                if (accountId <= 0 || accountId == account.id) return false;
            }
            return true;
        } catch (IOException | JSONException unavailable) {
            return false;
        }
    }

    void checkAccount(Binding saved) throws IOException {
        var current = account();
        if (saved != null) ensureAccount(current, saved);
    }

    boolean hasState(Binding binding) throws IOException {
        return boundHead(binding) != null;
    }

    void verifyRecoveryKey(Binding binding, String recoveryKey) throws IOException {
        var head = boundHead(binding);
        if (head == null) throw new IOException("同步仓库还没有可恢复的事项。");
        SyncEnvelope.open(binding.workspace, recoveryKey, head.ciphertext());
    }

    private SyncExchange.Head boundHead(Binding binding) throws IOException {
        var account = account();
        try { return readHead(verify(account, binding)); }
        catch (RepositoryAccessRequired denied) { throw installationOrAccessFailure(account, denied); }
    }

    public SyncState exchange(Binding binding, String recoveryKey, SyncState local) throws IOException {
        return exchangeBound(binding, recoveryKey, local).state;
    }

    record BoundState(Binding binding, SyncState state) {}

    BoundState exchangeBound(Binding binding, String recoveryKey, SyncState local) throws IOException {
        return exchangeBound(binding, recoveryKey, local, ignored -> {});
    }

    BoundState exchangeBound(Binding binding, String recoveryKey, SyncState local, SyncExchange.Validation validation) throws IOException {
        Objects.requireNonNull(binding);
        var account = account();
        ensureAccount(account, binding);
        var target = new SyncExchange.Repository() {
            private Binding current = binding;

            private RepositoryData verified() throws IOException {
                var destination = verify(account, current);
                current = destination.binding;
                return destination;
            }

            @Override public SyncExchange.Head read() throws IOException {
                return readHead(verified());
            }

            @Override public boolean put(String expectedRevision, byte[] ciphertext) throws IOException {
                var repository = verified();
                var body = object("message", "Update encrypted Qingsonghui state",
                        "content", Base64.getEncoder().encodeToString(ciphertext));
                if (expectedRevision != null) putJson(body, "sha", expectedRevision);
                var result = send("PUT", contentPath(repository), JSON, body, MAX_CONTENT_JSON);
                if (result.status == 200 || result.status == 201) return true;
                if (result.status == 409) return false;
                if (result.status == 422) {
                    var head = readHead(verified());
                    if (!Objects.equals(head == null ? null : head.revision(), expectedRevision)) return false;
                }
                throw repositoryFailure(result);
            }
        };
        try {
            var merged = SyncExchange.exchange(binding.workspace, recoveryKey, local, target, validation);
            return new BoundState(target.current, merged);
        } catch (RepositoryAccessRequired denied) { throw installationOrAccessFailure(account, denied); }
    }

    private RepositoryData locateOrCreate(Account account) throws IOException {
        var known = discover(account, null);
        if (known != null) return verifyListed(account, known);
        var path = "/repos/" + account.login + "/" + REPOSITORY;
        var existing = send("GET", path, JSON, null, MAX_METADATA);
        if (existing.status == 200) return repository(existing.json(), account, null);
        if (existing.status != 404) throw failure(existing);
        UUID workspace = UUID.randomUUID();
        var draft = object("name", REPOSITORY, "description", MARKER + workspace, "private", true,
                "auto_init", true, "has_issues", false, "has_projects", false, "has_wiki", false);
        var created = send("POST", "/user/repos", JSON, draft, MAX_METADATA);
        if (created.status == 201) {
            var provisioned = repository(created.json(), account, null);
            if (!workspace.equals(provisioned.binding.workspace) || !REPOSITORY.equalsIgnoreCase(provisioned.binding.repository)) {
                throw new IOException("GitHub 返回的仓库与本次创建请求不一致。");
            }
            return provisioned;
        }
        if (created.status == 422 || created.status == 409) {
            var concurrent = send("GET", path, JSON, null, MAX_METADATA);
            if (concurrent.status == 200) return repository(concurrent.json(), account, null);
            if (concurrent.status == 404) throw new IOException("同步仓库名称已占用，或当前 GitHub 授权看不到该仓库。");
            throw failure(concurrent);
        }
        throw failure(created);
    }

    private RepositoryData verify(Account account, Binding binding) throws IOException {
        ensureAccount(account, binding);
        var result = send("GET", "/repos/" + account.login + "/" + binding.repository, JSON, null, MAX_METADATA);
        if (result.status == 200) {
            var data = result.json();
            if (data.optLong("id", -1) == binding.repositoryId) return repository(data, account, binding);
        } else if (result.status != 404) {
            throw failure(result);
        }
        var found = discover(account, binding);
        if (found == null) throw new RepositoryAccessRequired();
        return verifyListed(account, found);
    }

    private RepositoryData verifyListed(Account account, Binding binding) throws IOException {
        var result = send("GET", "/repos/" + account.login + "/" + binding.repository, JSON, null, MAX_METADATA);
        if (result.status != 200) throw repositoryFailure(result);
        return repository(result.json(), account, binding);
    }

    private Binding discover(Account account, Binding expected) throws IOException {
        Binding selected = null;
        var seen = new HashSet<Long>();
        for (int page = 1; ; page++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            String path = "/user/repos?affiliation=owner&sort=full_name&direction=asc&per_page=" + REPOS_PER_PAGE + "&page=" + page;
            var result = send("GET", path, JSON, null, MAX_REPO_PAGE);
            if (result.status != 200) throw failure(result);
            try {
                var entries = new JSONArray(new String(result.body, StandardCharsets.UTF_8));
                if (entries.length() > REPOS_PER_PAGE) throw new IOException("无法核对 GitHub 仓库列表的分页。");
                for (int index = 0; index < entries.length(); index++) {
                    var entry = entries.getJSONObject(index);
                    long id = entry.getLong("id");
                    if (id <= 0 || !seen.add(id)) throw new IOException("GitHub 仓库列表已变化，请重试连接。");
                    if (expected != null) {
                        if (id == expected.repositoryId) return repository(entry, account, expected).binding;
                        continue;
                    }
                    if (!entry.optString("description", "").startsWith(MARKER)
                            || entry.getJSONObject("owner").getLong("id") != account.id) continue;
                    var binding = repository(entry, account, null).binding;
                    if (selected != null) throw new IOException("发现多个EasyDDL同步仓库，无法自动确定使用哪一个。");
                    selected = binding;
                }
                if (entries.length() < REPOS_PER_PAGE) return selected;
            } catch (JSONException invalid) { throw new IOException("GitHub 返回的仓库列表无法读取。", invalid); }
        }
    }

    private static void ensureAccount(Account account, Binding binding) throws IOException {
        if (binding.accountId != account.id) throw new IOException("请使用原来绑定的 GitHub 账号。");
    }

    private Account account() throws IOException {
        var result = send("GET", "/user", JSON, null, MAX_METADATA);
        if (result.status != 200) throw failure(result.status);
        var data = result.json();
        try {
            long id = data.getLong("id");
            String login = data.getString("login");
            if (id <= 0 || !login.matches("[A-Za-z0-9-]{1,39}") || !"User".equals(data.getString("type"))) {
                throw new IOException("请选择 GitHub 个人账号。");
            }
            return new Account(id, login);
        } catch (JSONException invalid) {
            throw new IOException("GitHub 账号信息不完整。", invalid);
        }
    }

    private static RepositoryData repository(JSONObject data, Account account, Binding expected) throws IOException {
        try {
            var owner = data.getJSONObject("owner");
            String name = data.getString("name");
            String description = data.optString("description", "");
            if (!data.getBoolean("private") || !"private".equals(data.getString("visibility"))
                    || data.optBoolean("archived") || data.optBoolean("disabled") || data.optBoolean("fork")
                    || owner.getLong("id") != account.id || !owner.getString("login").equalsIgnoreCase(account.login)
                    || !description.startsWith(MARKER)) {
                throw new IOException("当前仓库不符合EasyDDL私有同步仓库的绑定条件。");
            }
            String marker = description.substring(MARKER.length());
            UUID workspace = UUID.fromString(marker);
            if (!marker.equals(workspace.toString())) throw new IOException("同步仓库的工作区标识无效。");
            var binding = new Binding(account.id, data.getLong("id"), name, workspace);
            if (expected != null && (binding.repositoryId != expected.repositoryId || !workspace.equals(expected.workspace))) {
                throw new IOException("同步仓库已与原绑定不一致。");
            }
            return new RepositoryData(binding, account.login);
        } catch (JSONException | IllegalArgumentException invalid) {
            throw new IOException("同步仓库信息无效。", invalid);
        }
    }

    private SyncExchange.Head readHead(RepositoryData repository) throws IOException {
        var reply = send("GET", contentPath(repository), CONTENT, null, MAX_CONTENT_JSON);
        if (reply.status == 404) {
            var root = send("GET", repository.path() + "/contents", CONTENT, null, MAX_METADATA);
            if (root.status != 200) throw repositoryFailure(root);
            try {
                var entries = root.json().getJSONArray("entries");
                for (int i = 0; i < entries.length(); i++) {
                    if (FILE.equals(entries.getJSONObject(i).getString("name"))) {
                        throw new IOException("同步文件存在但暂时无法读取。");
                    }
                }
            } catch (JSONException invalid) { throw new IOException("无法核对同步仓库的文件列表。", invalid); }
            return null;
        }
        if (reply.status != 200) throw failure(reply);
        var data = reply.json();
        try {
            String sha = data.getString("sha");
            int size = data.getInt("size");
            if (!"file".equals(data.getString("type")) || !FILE.equals(data.getString("path"))
                    || !sha.matches("[0-9a-f]{40}") || size <= 0 || size > SyncEnvelope.MAX_BYTES) {
                throw new IOException("同步文件元数据无效。");
            }
            byte[] bytes = switch (data.getString("encoding")) {
                case "base64" -> decodeContent(data);
                case "none" -> null;
                default -> throw new IOException("同步文件编码不受支持。");
            };
            if (!matchesBlob(bytes, size, sha)) bytes = readBlob(repository, size, sha);
            return new SyncExchange.Head(sha, bytes);
        } catch (JSONException | IllegalArgumentException invalid) {
            throw new IOException("无法读取 GitHub 同步文件。", invalid);
        }
    }

    private byte[] readBlob(RepositoryData repository, int size, String sha) throws IOException {
        var reply = send("GET", repository.path() + "/git/blobs/" + sha, JSON, null, MAX_CONTENT_JSON);
        if (reply.status != 200) throw failure(reply);
        var blob = reply.json();
        byte[] bytes = decodeContent(blob);
        if (!"base64".equals(blob.optString("encoding")) || blob.optInt("size", -1) != size
                || !sha.equals(blob.optString("sha")) || !matchesBlob(bytes, size, sha)) {
            throw new IOException("同步文件与读取的仓库版本不一致。");
        }
        return bytes;
    }

    private static byte[] decodeContent(JSONObject data) {
        try { return Base64.getDecoder().decode(data.optString("content").replace("\r", "").replace("\n", "")); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private static boolean matchesBlob(byte[] bytes, int size, String sha) throws IOException {
        return bytes != null && bytes.length == size && gitSha(bytes).equals(sha);
    }

    private static String gitSha(byte[] bytes) throws IOException {
        try {
            var sha = MessageDigest.getInstance("SHA-1");
            sha.update(("blob " + bytes.length + "\0").getBytes(StandardCharsets.US_ASCII));
            var hex = new StringBuilder(40);
            for (byte value : sha.digest(bytes)) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16)).append(Character.forDigit(value & 15, 16));
            }
            return hex.toString();
        } catch (GeneralSecurityException unavailable) {
            throw new IOException("无法核对同步文件版本。", unavailable);
        }
    }

    private static boolean validRepositoryName(String name) {
        return name != null && name.matches("[A-Za-z0-9_.-]{1,100}") && !name.equals(".") && !name.equals("..");
    }

    private static String contentPath(RepositoryData repository) { return repository.path() + "/contents/" + FILE; }

    private Reply send(String method, String path, String accept, JSONObject body, int limit) throws IOException {
        return transport.request(method, path, accept, body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8), limit);
    }

    private static JSONObject object(Object... fields) throws IOException {
        var result = new JSONObject();
        for (int index = 0; index < fields.length; index += 2) putJson(result, (String) fields[index], fields[index + 1]);
        return result;
    }

    private static void putJson(JSONObject object, String field, Object value) throws IOException {
        try { object.put(field, value); }
        catch (JSONException invalid) { throw new IOException("无法生成 GitHub 请求。", invalid); }
    }

    private static IOException failure(int status) {
        if (status == 401) return new SignInRequired();
        return new IOException(switch (status) {
            case 403, 429 -> "GitHub 请求受限，请检查授权或稍后重试。";
            case 404 -> "无法读取已绑定的 GitHub 仓库，请检查访问权限。";
            default -> "GitHub 同步请求失败（" + status + "）。";
        });
    }

    private static IOException failure(Reply reply) {
        if (reply.status == 403 && reply.body.length > 0) {
            try {
                if ("Resource not accessible by integration".equalsIgnoreCase(reply.json().optString("message", ""))) {
                    return new RepositoryAccessRequired();
                }
            } catch (IOException invalid) {
                // Unrecognized error details fall back to the HTTP status.
            }
        }
        return failure(reply.status);
    }

    private static IOException repositoryFailure(Reply reply) {
        return reply.status == 404 ? new RepositoryAccessRequired() : failure(reply);
    }

    private static Reply request(Connections connections, String token, String verb, String path, String accept, byte[] body, int limit) throws IOException {
        URI target = API.resolve(path);
        for (int hop = 0; hop < 3; hop++) {
            if (!"https".equals(target.getScheme()) || !API.getHost().equalsIgnoreCase(target.getHost())
                    || target.getPort() != -1 && target.getPort() != 443 || target.getUserInfo() != null || target.getFragment() != null) {
                throw new IOException("GitHub 请求目标无法验证。");
            }
            var connection = connections.open(target);
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(8_000);
                connection.setReadTimeout(12_000);
                connection.setRequestMethod(verb);
                connection.setRequestProperty("Accept", accept);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                connection.setRequestProperty("X-GitHub-Api-Version", API_VERSION);
                connection.setRequestProperty("User-Agent", "Qingsonghui-Sync");
                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setFixedLengthStreamingMode(body.length);
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    try (var output = connection.getOutputStream()) { output.write(body); }
                }
                int status = connection.getResponseCode();
                if (verb.equals("GET") && (status == 301 || status == 302 || status == 307 || status == 308)) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw failure(status);
                    try { target = target.resolve(location); }
                    catch (IllegalArgumentException invalid) { throw new IOException("GitHub 返回的跳转地址无效。", invalid); }
                    continue;
                }
                if (status < 200 || status >= 300) {
                    return new Reply(status, status == 403 ? readError(connection) : new byte[0]);
                }
                if (connection.getContentLengthLong() > limit) throw new IOException("GitHub 同步响应超出大小限制。");
                try (var input = connection.getInputStream(); var output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    for (int count; (count = input.read(buffer)) != -1; ) {
                        if (output.size() + count > limit) throw new IOException("GitHub 同步响应超出大小限制。");
                        output.write(buffer, 0, count);
                    }
                    return new Reply(status, output.toByteArray());
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("GitHub 跳转次数超出限制。");
    }

    private static byte[] readError(HttpsURLConnection connection) {
        try (var input = connection.getErrorStream()) {
            if (input != null && connection.getContentLengthLong() <= MAX_ERROR) {
                var buffer = new byte[MAX_ERROR];
                int length = 0;
                while (length < buffer.length) {
                    int count = input.read(buffer, length, buffer.length - length);
                    if (count < 0) return Arrays.copyOf(buffer, length);
                    length += count;
                }
            }
        } catch (IOException unavailable) {
            // The response status still supports a generic retry message.
        }
        return new byte[0];
    }
}
