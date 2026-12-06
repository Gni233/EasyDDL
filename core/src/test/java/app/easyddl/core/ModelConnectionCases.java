package app.easyddl.core;

import javax.net.ssl.SSLException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;

public final class ModelConnectionCases {
    public static void main(String[] args) throws Exception {
        var completion = URI.create("https://demo.demo-tail.ts.net:8443/tenant%2Fteam/v1/chat/completions");
        require(ModelConnection.modelsEndpoint(completion).toString().equals("https://demo.demo-tail.ts.net:8443/tenant%2Fteam/v1/models"),
                "the same HTTPS origin and raw prefix are used for model discovery");
        var local = URI.create("http://127.0.0.1:27864/v1/chat/completions");
        require(ModelConnection.modelsEndpoint(local, true).toString().equals("http://127.0.0.1:27864/v1/models"),
                "desktop discovery can opt in to its existing loopback HTTP policy");
        for (var address : List.of(local.toString(), "http://example.test/v1/chat/completions", "https://user@example.test/chat/completions",
                "https://example.test/chat/completions?q=test", "https://example.test/chat/completions#models", "https://example.test/v1")) {
            try {
                ModelConnection.modelsEndpoint(URI.create(address));
                throw new AssertionError("invalid model discovery endpoint was accepted");
            } catch (IllegalArgumentException rejected) {
                require(rejected.getMessage().contains("HTTPS"), "invalid endpoint is reported safely");
            }
        }
        try {
            ModelConnection.modelsEndpoint(URI.create("http://example.test/v1/chat/completions"), true);
            throw new AssertionError("desktop loopback opt-in allowed remote HTTP");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("HTTPS"), "remote HTTP remains rejected");
        }
        var response = "{\"data\":[{\"id\":\"local:small\"},{\"id\":9},{\"id\":\"local:small\"},"
                + "null,{\"id\":\"\u202eother\"},{\"id\":\"space name\"},{\"id\":\"deepseek-flash\",\"name\":\"Display name\"}]}";
        require(ModelConnection.modelIds(response).equals(List.of("local:small", "deepseek-flash")),
                "discovery displays well-formed distinct IDs in provider order");
        for (var body : List.of("<html>proxy homepage</html>", "{\"data\":[]}", "{\"data\":{}}")) {
            try {
                ModelConnection.modelIds(body);
                throw new AssertionError("an unusable provider reply was accepted");
            } catch (ModelConnection.Failure expected) {
                require(expected.getMessage().contains("手动填写"), "an absent model list leaves manual configuration available");
            }
        }
        require(ModelConnection.modelListHttp(404).getMessage().contains("手动填写")
                && ModelConnection.modelListHttp(403).getMessage().contains("API Key")
                && ModelConnection.modelListHttp(307).getMessage().contains("跳转"), "connection and unsupported-list errors remain distinct");
        require(ModelConnection.network(completion, new UnknownHostException()).getMessage().contains("分流")
                && ModelConnection.network(completion, new SSLException("fixture")).getMessage().contains("完整域名和端口"),
                "private HTTPS and split tunnel failures give a relevant action");
        System.out.println("PASS model discovery path, catalog, manual fallback, and private endpoint diagnostics");
    }

    private static void require(boolean valid, String detail) { if (!valid) throw new AssertionError(detail); }
}
