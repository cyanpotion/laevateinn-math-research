package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.Access;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.Status;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.JSON;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.invalid;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.require;

/** Single-registration management sessions. No model turn, paper, ChatGPT login or unrelated server. */
final class CodexMcpManagement {
    private CodexMcpManagement() {}

    @FunctionalInterface private interface Operation<T> {
        T run(CodexAppServer server) throws IOException;
    }

    private static <T> T run(Access access, Path executable, CodexNetwork network, boolean login, Operation<T> operation)
            throws IOException {
        var root = Files.createTempDirectory("lm-mcp-").toAbsolutePath().normalize();
        try (access; var server = CodexAppServer.open(executable, root, "unused-mcp-management", network, false, access)) {
            T result = operation.run(server);
            access.persist(login);
            return result;
        } finally {
            remove(root);
        }
    }

    /** Delete the native OAuth file first, including on cancelled or failed logins. */
    private static void remove(Path root) throws IOException {
        if (!RecoveryFiles.attributes(root).isDirectory()) throw invalid();
        var home = root.resolve("codex-home");
        if (Files.exists(home) && RecoveryFiles.attributes(home).isDirectory()) {
            Files.deleteIfExists(home.resolve(".credentials.json"));
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                require(RecoveryFiles.attributes(dir).isDirectory());
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** The native file must contain only the registration bound to this protected record. */
    static String validate(byte[] bytes, Entry entry) throws IOException {
        try {
            var credentials = JSON.readTree(bytes);
            require(!entry.url().isEmpty() && credentials.isObject() && credentials.size() == 1);
            var value = credentials.iterator().next();
            require(entry.name().equals(value.path("server_name").textValue())
                    && entry.url().equals(value.path("server_url").textValue()));
            String token = value.path("access_token").textValue();
            require(token != null && !token.isBlank() && token.chars().allMatch(c -> c > 32 && c < 127));
            return token;
        } catch (IOException | RuntimeException malformed) {
            throw invalid();
        }
    }

    static Status status(Access access, Path executable, CodexNetwork network, Consumer<URI> showUrl) throws IOException {
        var entry = access.entry();
        if (showUrl != null) require(!entry.url().isEmpty());
        return run(access, executable, network, showUrl != null, server -> {
            if (showUrl != null) login(access, entry, showUrl);
            var page = access.rpc().request("mcpServerStatus/list",
                    Map.of("serverName", entry.name(), "detail", "full"));
            // This process has one registration and one environment. A second match is ambiguous.
            var data = page.path("data");
            require(data.isArray() && data.size() == 1 && !page.hasNonNull("nextCursor"));
            return project(data.get(0), entry);
        });
    }

    static Status project(JsonNode record, Entry entry) throws IOException {
        require(entry.name().equals(record.path("name").textValue())
                && !record.hasNonNull("pluginId")
                && (!record.hasNonNull("environmentId") || "local".equals(record.path("environmentId").textValue()))
                && Objects.equals(entry.url().isEmpty() ? null : entry.url(), record.path("httpUrl").textValue()));
        String auth = record.path("authStatus").asText("");
        require(Set.of("unknown", "unsupported", "notLoggedIn", "bearerToken", "oAuth").contains(auth));
        String runtime = record.path("runtimeStatus").textValue();
        if (runtime == null) {
            if ("notLoggedIn".equals(auth) && !record.hasNonNull("serverInfo")) runtime = "authenticationRequired";
            else if (record.hasNonNull("toolsError")) runtime = "failed";
            else runtime = record.hasNonNull("serverInfo") ? "connected" : "notStarted";
        }
        require(Set.of("notStarted", "starting", "connected", "authenticationRequired",
                "failed", "cancelled", "disabled").contains(runtime));
        var tools = record.path("tools");
        require(tools.isObject());
        var names = new ArrayList<String>();
        for (var pair : tools.properties()) {
            String name = pair.getKey();
            if (name.matches("[A-Za-z0-9_.-]+") && name.equals(pair.getValue().path("name").textValue())) {
                names.add(name);
            }
        }
        names.sort(String::compareTo);
        return new Status(runtime, auth, names);
    }

    private static void login(Access access, Entry entry, Consumer<URI> showUrl) throws IOException {
        var rpc = access.rpc();
        var start = rpc.request("mcpServer/oauth/login", Map.of("name", entry.name()));
        String id = start.path("loginId").textValue();
        require(id != null && !id.isBlank());
        URI address;
        try {
            address = URI.create(start.path("authorizationUrl").textValue());
        } catch (RuntimeException malformed) {
            throw invalid();
        }
        require(CodexMcpServices.allowed(address, CodexMcpServices.loopback(URI.create(entry.url()))));
        access.check();
        showUrl.accept(address); // The UI prompts separately. The backend never opens a browser.
        while (true) {
            var event = rpc.event(Long.MAX_VALUE).body();
            if (!CodexMcp.OAUTH.equals(event.path("method").textValue())) continue;
            var result = event.path("params");
            if (!id.equals(result.path("loginId").textValue()) || !entry.name().equals(result.path("name").textValue())
                    || result.hasNonNull("threadId")) continue;
            require(result.path("success").booleanValue() && !result.hasNonNull("error"));
            access.check();
            return;
        }
    }

    static String call(Access access, String tool, String arguments, Path executable, CodexNetwork network)
            throws IOException {
        Entry entry = access.entry();
        require(entry.tools().contains(tool));
        JsonNode object;
        try {
            object = JSON.readTree(arguments);
        } catch (IOException | RuntimeException malformed) {
            throw invalid();
        }
        require(object.isObject());
        return run(access, executable, network, false, server -> {
            String thread = server.startRoundThread("gpt-5.4", "Local MCP tool test.");
            access.check();
            var result = access.rpc().request("mcpServer/tool/call", Map.of("threadId", thread,
                    "server", entry.name(), "tool", tool, "arguments", object));
            require(!result.path("isError").booleanValue() && result.path("content").isArray());
            var text = new ArrayList<String>();
            for (var item : result.path("content")) {
                if ("text".equals(item.path("type").textValue()))
                    ResponsesClient.publicProgress(item.path("text").textValue()).ifPresent(text::add);
            }
            return String.join("\n", text);
        });
    }
}
