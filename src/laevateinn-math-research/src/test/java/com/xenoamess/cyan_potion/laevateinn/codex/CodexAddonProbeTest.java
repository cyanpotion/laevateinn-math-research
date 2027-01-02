package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Kind;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** A local plugin and loopback fixtures. No OAuth, user home, external tools or live model. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class CodexAddonProbeTest {
    @TempDir Path root;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final AtomicInteger calls = new AtomicInteger();

    @Test void nativeAppPolicyDoesNotCarryGameCredentialsOrStartLogin() throws Exception {
        var items = CodexAddonCatalog.apps(List.of(JSON.readTree("""
                {"id":"connector_fixture","name":"Fixture","isAccessible":true,"isEnabled":true}
                """)));
        var selected = new CodexAddonTurn(items, null) {
            public boolean valid() { return true; }
        };
        Path exe = Path.of(System.getProperty("laevateinn.codex.executable"));
        var process = CodexProcess.prepare(exe, root, "unused-probe", CodexNetwork.DIRECT);
        selected.configure(process.command(), Path.of(process.environment().get("CODEX_HOME")));
        CodexProcess.deviceLogin(process);
        assertFalse(process.environment().containsKey("ACCESS_TOKEN"));
        assertFalse(process.command().toString().contains("unused-probe"));
        try (var rpc = new CodexStdio(process.start())) {
            rpc.request("initialize", Map.of("clientInfo", Map.of("name", "probe", "version", "1"),
                    "capabilities", Map.of("experimentalApi", true)));
            rpc.send(Map.of("method", "initialized"));
            var config = rpc.request("config/read", Map.of("includeLayers", false)).path("config");
            CodexProcess.verifyDeviceLogin(config);
            assertTrue(selected.verify(config));
            assertTrue(config.at("/apps/connector_fixture/enabled").booleanValue());
            assertFalse(config.at("/apps/_default/enabled").booleanValue());
            assertFalse(config.at("/features/plugins").booleanValue());
        }
    }

    @Test void nativeSkillAndPluginRoundTrip() throws Exception {
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fixture.createContext("/mcp", exchange -> {
            try (exchange) {
                if (!"POST".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                var request = JSON.readTree(exchange.getRequestBody());
                if (!request.has("id")) {
                    exchange.sendResponseHeaders(202, -1);
                    return;
                }
                Object result = switch (request.path("method").asText()) {
                    case "initialize" -> Map.of("protocolVersion", request.at("/params/protocolVersion").asText(),
                            "capabilities", Map.of("tools", Map.of()), "serverInfo", Map.of("name", "math", "version", "1"));
                    case "tools/list" -> Map.of("tools", List.of(Map.of("name", "count", "description", "Count",
                            "inputSchema", Map.of("type", "object"), "annotations", Map.of("readOnlyHint", true))));
                    case "tools/call" -> {
                        calls.incrementAndGet();
                        yield Map.of("content", List.of(Map.of("type", "text", "text", "Eight units")));
                    }
                    default -> Map.of();
                };
                var bytes = JSON.writeValueAsBytes(Map.of("jsonrpc", "2.0", "id", request.get("id"), "result", result));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        fixture.start();
        try {
            exercise(fixture);
        } finally {
            fixture.stop(0);
        }
    }

    private void exercise(HttpServer fixture) throws Exception {
        Path exe = Path.of(System.getProperty("laevateinn.codex.executable"));
        var identity = UUID.randomUUID();
        var granted = new AtomicBoolean(true);
        var addons = new CodexAddons(identity, exe, root, new NetworkProxy(root), granted::get);
        var market = Files.createDirectory(root.resolve("market"));
        Files.writeString(Files.createDirectories(market.resolve(".agents/plugins")).resolve("marketplace.json"), """
                {"name":"math-market","plugins":[{"name":"math-note","source":{"source":"local","path":"./plugins/math-note"},
                 "policy":{"installation":"AVAILABLE","authentication":"ON_INSTALL"},"category":"Math"}]}
                """);
        var plugin = market.resolve("plugins/math-note");
        Files.writeString(Files.createDirectories(plugin.resolve(".codex-plugin")).resolve("plugin.json"), """
                {"name":"math-note","version":"1.0.0","description":"Private local fixture","skills":"./skills/"}
                """);
        Files.writeString(plugin.resolve(".mcp.json"), """
                {"mcpServers":{"arith":{"url":"http://127.0.0.1:%d/mcp"}}}
                """.formatted(fixture.getAddress().getPort()));
        skill(plugin.resolve("skills/lesson"), "lesson");
        skill(plugin.resolve("skills/skipped"), "skipped");
        var extras = root.resolve("extra");
        skill(extras.resolve("abacus"), "abacus");
        skill(extras.resolve("private"), "private");
        addons.addSkillRoot(extras);
        var skill = find(addons.list(Kind.SKILL), "abacus");
        assertTrue(skill.enabled());
        addons.enable(skill, false);
        var disabled = find(addons.list(Kind.SKILL), "abacus");
        assertFalse(disabled.enabled());
        assertThrows(IOException.class, () -> addons.select(disabled, true));
        addons.enable(disabled, true);
        addons.addMarketplace(market.toString());
        var listed = find(addons.list(Kind.PLUGIN), "math-note");
        assertFalse(listed.installed());
        assertTrue(addons.install(listed).isEmpty());
        var installed = find(addons.list(Kind.PLUGIN), "math-note");
        assertTrue(installed.installed());
        assertTrue(installed.enabled());
        addons.enable(installed, false);
        var off = find(addons.list(Kind.PLUGIN), "math-note");
        assertFalse(off.enabled());
        addons.enable(off, true);
        var on = find(addons.list(Kind.PLUGIN), "math-note");
        addons.select(on, true);
        var options = addons.list(Kind.SKILL);
        assertTrue(find(options, "math-note:lesson").enabled());
        var before = addons.selection();
        addons.enable(find(options, "math-note:skipped"), false);
        assertFalse(before.valid());
        addons.select(find(options, "abacus"), true);
        var selected = addons.selection();
        assertTrue(selected.valid());
        assertTrue(find(addons.list(Kind.SKILL), "abacus").selected());
        assertSame(selected, addons.selection());

        var capabilities = new CodexCapabilities(selected, false, null, granted::get);
        var process = CodexProcess.prepare(exe, root.resolve("chat"), "unused-probe", CodexNetwork.DIRECT, false, capabilities);
        Path home = Path.of(process.environment().get("CODEX_HOME"));
        assertFalse(Files.exists(home.resolve("config.toml")));
        var posts = new ConcurrentLinkedQueue<JsonNode>();
        fixture.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var body = JSON.readTree(exchange.getRequestBody());
                posts.add(body);
                if (posts.size() == 1) {
                    String namespace = body.path("tools").valueStream()
                            .filter(tool -> tool.toString().contains("\"count\""))
                            .map(tool -> tool.path("name").asText()).findFirst().orElse("unavailable");
                    CodexRoundProbeTest.stream(exchange, """
                            data: {"type":"response.created","response":{"id":"resp_one","status":"in_progress"}}

                            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","id":"fc_one","call_id":"call_one","namespace":"%s","name":"count","arguments":"{}"}}

                            data: {"type":"response.completed","response":{"id":"resp_one","status":"completed","output":[]}}

                            """.formatted(namespace));
                    return;
                }
                CodexRoundProbeTest.stream(exchange, """
                        data: {"type":"response.created","response":{"id":"resp_fixture","status":"in_progress"}}

                        data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"fixture","role":"assistant","phase":"final_answer","content":[]}}

                        data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"fixture","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"OK"}]}}

                        data: {"type":"response.completed","response":{"id":"resp_fixture","status":"completed","output":[]}}

                        """);
            }
        });
        String prefix = "model_providers." + CodexProcess.PROVIDER + ".base_url=";
        int index = process.command().indexOf(prefix + "'https://api.openai.com/v1'");
        assertTrue(index >= 0);
        process.command().set(index, prefix + "'http://127.0.0.1:" + fixture.getAddress().getPort() + "/v1'");
        try (var rpc = new CodexStdio(process.start());
             var server = new CodexAppServer(rpc, process, false, capabilities)) {
            var init = rpc.request("initialize", Map.of("clientInfo", Map.of("name", "probe", "version", "1"),
                    "capabilities", Map.of("experimentalApi", true)));
            assertEquals(home.toString(), init.path("codexHome").textValue());
            rpc.send(Map.of("method", "initialized"));
            var config = rpc.request("config/read", Map.of("includeLayers", false)).path("config");
            assertTrue(selected.verify(config));
            assertTrue(config.at("/features/hooks").isBoolean());
            assertFalse(config.at("/features/hooks").booleanValue());
            assertFalse(CodexAddons.Selection.NONE.verify(config));
            var work = process.directory().toPath();
            var names = CodexAddonCatalog.skills(rpc::request, work).stream().filter(i -> i.path("enabled").asBoolean())
                    .map(i -> i.path("name").asText()).toList();
            assertFalse(names.contains("math-note:skipped"));
            assertTrue(names.contains("math-note:lesson"));
            assertTrue(names.contains("abacus"));
            assertFalse(names.contains("private"));
            var input = selected.input(rpc, home, work, List.of(Map.of("type", "text", "text", "Question")));
            assertEquals("plugin://math-note@math-market", input.get(1).get("path"));
            assertEquals("mention", input.get(1).get("type"));
            assertEquals("abacus", input.get(2).get("name"));
            assertEquals("skill", input.get(2).get("type"));
            assertTrue(Path.of(input.get(2).get("path")).startsWith(home));
            server.startChatThread("gpt-5.4", "Study arithmetic.", 0, 0);
            server.startTurn("Please count.", "high");
            var result = server.awaitCompletion(Duration.ofSeconds(30), ignored -> {});
            assertEquals(1, calls.get(), result.toString());
            assertEquals(2, posts.size());
            var first = posts.remove().path("input").toString();
            assertTrue(first.contains("Please count."));
            assertTrue(first.contains("Use a short answer."));
            assertTrue(first.contains("math-note"));
            assertFalse(first.contains("private/SKILL.md"));
            assertTrue(posts.remove().path("input").toString().contains("Eight units"));
            assertEquals("OK", result.text());
        }
        addons.uninstall(find(addons.list(Kind.PLUGIN), "math-note"));
        assertFalse(selected.valid());
        assertFalse(find(addons.list(Kind.PLUGIN), "math-note").installed());
        var other = new CodexAddons(UUID.randomUUID(), exe, root, new NetworkProxy(root), granted::get);
        assertTrue(other.list(Kind.PLUGIN).stream().noneMatch(e -> e.name().equals("math-note")));
        var last = addons.selection();
        granted.set(false);
        assertFalse(last.valid());
        assertThrows(IOException.class, () -> addons.list(Kind.SKILL));
        assertSame(CodexAddons.Selection.NONE, addons.selection());
    }

    private static void skill(Path folder, String name) throws IOException {
        Files.writeString(Files.createDirectories(folder).resolve("SKILL.md"),
                "---\nname: " + name + "\ndescription: A local fixture\n---\nUse a short answer.\n");
    }

    private static Entry find(List<Entry> list, String name) {
        return list.stream().filter(entry -> entry.name().equals(name)).findFirst().orElseThrow();
    }
}
