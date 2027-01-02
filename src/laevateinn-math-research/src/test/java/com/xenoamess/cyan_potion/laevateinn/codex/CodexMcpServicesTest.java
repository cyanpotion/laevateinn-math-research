package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.Entry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.JSON;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork.DIRECT;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class CodexMcpServicesTest {
    private static final String NATIVE = "laevateinn.codex.executable";
    private static final String URL = "https://example.org/mcp";
    private final UUID owner = UUID.randomUUID();
    @TempDir Path profile;

    private CodexMcpServices services() { return new CodexMcpServices(profile, owner); }

    private static Entry entry(String url) {
        return new Entry("library", url, true, Set.of("lookup"), Set.of("login.example.org"));
    }

    @Test void grantsAreOwnerScopedAndInvalidatedByAnotherWindow() throws Exception {
        var services = services();
        services.save(null, entry(URL));
        assertEquals(List.of(entry(URL)), services().list());
        assertTrue(new CodexMcpServices(profile, UUID.randomUUID()).list().isEmpty());
        assertThrows(IOException.class, () -> services.save(null, entry(URL)));
        var confirmation = services.expecting(entry(URL));
        var grant = services.access();
        assertEquals(services.revision(), UUID.fromString(services().revision()).toString());
        assertEquals(1, grant.servers().size());
        assertTrue(grant.valid());
        services().save("library", entry("https://different.example.org/other"));
        assertFalse(grant.valid());
        assertThrows(IOException.class, () -> confirmation.enable("library", true));
        assertThrows(IOException.class, () -> confirmation.remove("library"));
        assertFalse(services.enabled());
        assertTrue(services.list().getFirst().tools().isEmpty());
        services.enable("library", true);
        assertTrue(services.enabled());
        assertTrue(services.access().servers().isEmpty());
        assertTrue(services.revision().isEmpty());
        services.logout("library");
        assertFalse(services.enabled());
        services.remove("library");
        assertTrue(services.list().isEmpty());
    }

    @Test void onlyExplicitDestinationsAndLiteralArgumentsAreStored() throws Exception {
        var services = services();
        for (String url : List.of("https://user:pass@example.org", "https://example.org?token=unit",
                "http://192.168.1.1", "https://example.org:0", "https://example.org/path#data",
                "http://localhost.example.org", "file:///etc/passwd", "https://example.org/'", "bad\naddress")) {
            assertThrows(IOException.class, () -> services.save(null, entry(url)));
        }
        var local = java();
        for (var bad : List.of(new Entry("codex_apps", URL, true, Set.of(), Set.of()),
                new Entry("tool.bad", URL, true, Set.of(), Set.of()),
                new Entry("tool", "", false, Set.of(), Set.of(), "program.exe", List.of()),
                new Entry("tool", "", false, Set.of(), Set.of(), local, List.of("--api-key", "sensitive")),
                new Entry("tool", "", false, Set.of(), Set.of(), local, List.of("one','two")),
                new Entry("tool", URL, false, Set.of(), Set.of("*.invalid")),
                new Entry("tool", URL, false, Set.of("invalid tool"), Set.of()))) {
            assertThrows(IOException.class, () -> services.save(null, bad));
        }
        assertTrue(services.list().isEmpty());
        services.save(null, entry(URL));
        var arg = "{\"x\":1,\"x\":2}";
        assertThrows(IOException.class, () -> services.call("library", "other", "{}", null, DIRECT));
        assertThrows(IOException.class, () -> services.call("library", "lookup", arg, null, DIRECT));
        assertThrows(IOException.class, () -> services.call("library", "lookup", "[]", null, DIRECT));
        services.enable("library", false);
        assertThrows(IOException.class, () -> services.status("library", null, DIRECT));
        assertThrows(IOException.class, () -> services.login("library", null, DIRECT, uri -> fail()));
    }

    @Test void strictEffectiveConfigurationRejectsScopeOrToolDrift() throws Exception {
        var services = services();
        services.save(null, entry(URL));
        var process = new ProcessBuilder("codex", "-c", "mcp_servers={}");
        process.environment().put("CODEX_HOME", profile.toString());
        var grant = services.access();
        grant.prepare(process);
        assertTrue(process.command().getLast().contains("enabled_tools=['lookup']"));
        var expected = JSON.readTree("""
                {"mcp_oauth_credentials_store":"file","mcp_servers":{"library":{"environment_id":"local",
                  "url":"https://example.org/mcp","enabled":true,"enabled_tools":["lookup"],
                  "tools":{"lookup":{"approval_mode":"approve"}}}}}
                """);
        for (var key : List.of("environment_id", "enabled_tools", "tools", "url", "enabled", "command")) {
            JsonNode changed = expected.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) changed.at("/mcp_servers/library")).put(key, "wrong");
            assertThrows(IOException.class, () -> grant.verify(changed));
        }
        grant.verify(expected);
        assertTrue(expected.path("mcp_servers").isEmpty());
    }

    @Test void urlCardRequiresAnOpenAndStillAuthorizedQuestion() throws Exception {
        var server = new CodexMcp.Server("library", "local", Set.of("lookup"), entry(URL).urlHosts(), Set.of(), Set.of());
        var form = new CodexMcpForm(JSON.readTree("""
                {"mode":"url","message":"Sign in","elicitationId":"unit",
                 "url":"https://login.example.org/verify?state=unit"}
                """), server);
        assertNull(form.authorizationUrl());
        assertFalse(form.prompt().contains("state"));
        var live = new java.util.concurrent.atomic.AtomicBoolean(true);
        form.allowUrl(live::get);
        assertEquals("login.example.org", form.authorizationUrl().getHost());
        live.set(false);
        assertNull(form.authorizationUrl());
        live.set(true);
        form.expire();
        assertNull(form.authorizationUrl());
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", java.io.File.separatorChar == '\\' ? "java.exe" : "java")
                .toAbsolutePath().toString();
    }

    private static Path executable() { return Path.of(System.getProperty(NATIVE)).toAbsolutePath(); }

    /** A pinned local process. Its tools are hidden if it inherits the parent inference token. */
    public static final class Stdio {
        public static void main(String[] args) throws Exception {
            var input = new java.io.BufferedReader(new java.io.InputStreamReader(System.in, UTF_8));
            String line;
            while ((line = input.readLine()) != null) {
                var message = JSON.readTree(line);
                if (!message.has("id")) continue;
                var method = message.path("method").asText();
                Object response = switch (method) {
                    case "initialize" -> Map.of("protocolVersion", message.at("/params/protocolVersion").asText(),
                            "capabilities", Map.of("tools", Map.of()),
                            "serverInfo", Map.of("name", "stdio", "version", "1"));
                    case "tools/list" -> Map.of("tools", System.getenv("ACCESS_TOKEN") == null
                            && System.getenv().keySet().stream().noneMatch(key -> key.startsWith("LM_MCP_BEARER_"))
                            ? List.of(Http.tool("lookup")) : List.of());
                    case "tools/call" -> Map.of("content", List.of(Map.of("type", "text", "text", args[0])));
                    default -> Map.of();
                };
                System.out.println(JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", message.path("id"),
                        "result", response)));
            }
        }
    }

    @Test @EnabledIfSystemProperty(named = NATIVE, matches = ".+")
    void nativeStdioReceivesLiteralArgumentsWithoutAnInferenceLogin() throws Exception {
        String path = java.util.stream.Stream.of(Stdio.class, CodexMcpServices.class, com.fasterxml.jackson.databind.ObjectMapper.class,
                        com.fasterxml.jackson.core.JsonFactory.class, com.fasterxml.jackson.annotation.JsonInclude.class)
                .map(type -> type.getProtectionDomain().getCodeSource().getLocation())
                .map(url -> Path.of(URI.create(url.toString())).toString()).distinct()
                .collect(Collectors.joining(java.io.File.pathSeparator));
        var services = services();
        String input = "one literal argument & more";
        services.save(null, new Entry("local_tool", "", true, Set.of("lookup"), Set.of(), java(),
                List.of("-Djava.io.tmpdir=" + profile, "-Duser.home=" + profile, "-cp", path,
                        Stdio.class.getName(), input)));
        var status = services.status("local_tool", executable(), DIRECT);
        assertEquals("connected", status.runtimeStatus(), status.toString());
        assertEquals(List.of("lookup"), status.tools());
        assertEquals(input, services.call("local_tool", "lookup", "{}", executable(), DIRECT));
    }

    @Test @EnabledIfSystemProperty(named = NATIVE, matches = ".+")
    void nativeModelTurnOnlyOffersTheSelectedTool() throws Exception {
        modelTurn("lookup", true);
    }

    @Test @EnabledIfSystemProperty(named = NATIVE, matches = ".+")
    void nativeModelCannotCallAnUnselectedToolByGuessingItsName() throws Exception {
        modelTurn("other", false);
    }

    private void modelTurn(String tool, boolean permitted) throws Exception {
        try (var mock = new Http(false)) {
            var posts = new java.util.concurrent.ConcurrentLinkedQueue<JsonNode>();
            mock.server.createContext("/v1/responses", exchange -> {
                try (exchange) {
                    posts.add(JSON.readTree(exchange.getRequestBody()));
                    CodexRoundProbeTest.stream(exchange, posts.size() == 1 ? TOOL.replace("lookup", tool) : DONE);
                }
            });
            var services = services();
            services.save(null, entry(mock.endpoint()));
            var builder = CodexProcess.prepare(executable(), profile.resolve("loopback"), "unused-loopback-probe",
                    DIRECT, false);
            String key = "model_providers." + CodexProcess.PROVIDER + ".base_url=";
            int index = builder.command().indexOf(key + "'https://api.openai.com/v1'");
            assertTrue(index >= 0);
            builder.command().set(index, key + "'" + mock.origin + "/v1'");
            assertTrue(builder.command().stream().noneMatch(arg -> arg.contains("api.openai.com")));
            try (var access = services.access()) {
                access.prepare(builder);
                var rpc = new CodexStdio(builder.start());
                try (var server = new CodexAppServer(rpc, builder, false)) {
                    rpc.request("initialize", Map.of("clientInfo", Map.of("name", "fixture", "version", "1"),
                            "capabilities", Map.of("experimentalApi", true)));
                    rpc.send(Map.of("method", "initialized"));
                    var config = rpc.request("config/read", Map.of("includeLayers", false)).path("config");
                    access.verify(config);
                    access.attach(rpc);
                    server.startRoundThread("gpt-5.4", "Use the mock library.");
                    server.startTurn("Find a book.", "high");
                    server.mcp(access.servers());
                    var result = server.awaitCompletion(java.time.Duration.ofSeconds(30), text -> {});
                    assertEquals(permitted ? 1 : 0, mock.calls.get(), () -> posts.stream().skip(1).findFirst()
                            .map(post -> post.path("input").toString()).orElse(result.toString()));
                    assertTrue(result.successful(), result.toString());
                    assertEquals("Done", result.text());
                }
            }
            assertEquals(2, posts.size());
            var tools = posts.remove().path("tools").toString();
            assertTrue(tools.contains("lookup"), tools);
            assertFalse(tools.contains("\"other\""));
            assertEquals(permitted, posts.remove().path("input").toString().contains("found book"));
        }
    }

    private static final String TOOL = """
            data: {"type":"response.created","response":{"id":"resp_call","status":"in_progress"}}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","id":"fc_unit","call_id":"call_unit","namespace":"mcp__library","name":"lookup","arguments":"{\\"field\\":\\"book\\"}"}}

            data: {"type":"response.completed","response":{"id":"resp_call","status":"completed","output":[],"usage":{"input_tokens":10,"input_tokens_details":{"cached_tokens":0},"output_tokens":2,"output_tokens_details":{"reasoning_tokens":0},"total_tokens":12}}}

            """;
    private static final String DONE = """
            data: {"type":"response.created","response":{"id":"resp_done","status":"in_progress"}}

            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_final","role":"assistant","phase":"final_answer","content":[]}}

            data: {"type":"response.output_text.delta","item_id":"msg_final","output_index":0,"content_index":0,"delta":"Done"}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_final","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"Done"}]}}

            data: {"type":"response.completed","response":{"id":"resp_done","status":"completed","output":[],"usage":{"input_tokens":10,"input_tokens_details":{"cached_tokens":0},"output_tokens":2,"output_tokens_details":{"reasoning_tokens":0},"total_tokens":12}}}

            """;

    @Test @EnabledIfSystemProperty(named = NATIVE, matches = ".+")
    void nativeHttpDiscoveryToolCallAndRevocation() throws Exception {
        try (var mock = new Http(false)) {
            var services = services();
            services.save(null, entry(mock.endpoint()));
            var status = services.status("library", executable(), DIRECT);
            assertEquals("connected", status.runtimeStatus(), status.toString());
            assertEquals(List.of("lookup", "other"), status.tools());
            assertEquals("found result", services.call("library", "lookup", "{\"field\":\"result\"}", executable(), DIRECT));
            assertEquals(1, mock.calls.get());
            var access = services.access();
            try (var server = CodexAppServer.open(executable(), profile.resolve("chat"), "test", DIRECT, false, access)) {
                assertNotNull(server.startRoundThread("gpt-5.4", "Local test."));
                assertTrue(access.rpc().connected());
                services().enable("library", false);
                assertFalse(access.rpc().connected());
                assertFalse(access.valid());
            }
        }
    }

    @Test @EnabledIfSystemProperty(named = NATIVE, matches = ".+")
    void nativeOAuthRoundTripStaysOutOfConversationAndProfile() throws Exception {
        try (var mock = new Http(true)) {
            var services = services();
            services.save(null, entry(mock.endpoint()));
            var previous = services.access();
            var status = services.login("library", executable(), DIRECT, mock::authorize);
            assertEquals("oAuth", status.authStatus(), status.toString());
            assertFalse(previous.valid());
            assertEquals("oAuth", services().status("library", executable(), DIRECT).authStatus());
            assertEquals("found result", services.call("library", "lookup", "{\"field\":\"result\"}", executable(), DIRECT));
            var root = profile.resolve("chat");
            try (var server = services.open(executable(), root, "test", DIRECT, false)) {
                String id = server.startRoundThread("gpt-5.4", "Local test.");
                assertFalse(id.isBlank());
                var result = server.historyRpc().request("mcpServer/tool/call", Map.of("threadId", id,
                        "server", "library", "tool", "lookup", "arguments", Map.of("field", "live")));
                assertEquals("found live", result.at("/content/0/text").asText());
                assertFalse(Files.exists(root.resolve("codex-home/.credentials.json")));
            }
            assertFalse(Files.readString(profile.resolve("mcp/" + owner + ".json")).contains("unit-bearer"));
            services.logout("library");
            services.enable("library", true);
            assertNotEquals("oAuth", services().status("library", executable(), DIRECT).authStatus());
        }
    }

    /** Loopback only. The simulated authorization agent visits just the native localhost callback. */
    private static final class Http implements AutoCloseable {
        final HttpServer server;
        final String origin;
        final boolean oauth;
        final AtomicInteger calls = new AtomicInteger();

        Http(boolean oauth) throws IOException {
            this.oauth = oauth;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            origin = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/", this::handle);
            server.start();
        }

        String endpoint() { return origin + "/mcp"; }

        void authorize(URI url) {
            assertTrue(url.toString().startsWith(origin + "/authorize?"));
            var query = Arrays.stream(url.getRawQuery().split("&")).map(field -> field.split("=", 2))
                    .collect(Collectors.toMap(pair -> pair[0], pair -> URLDecoder.decode(pair[1], UTF_8)));
            var redirect = URI.create(query.get("redirect_uri"));
            assertTrue(CodexMcpServices.loopback(redirect));
            assertEquals("http", redirect.getScheme());
            try {
                var target = URI.create(redirect + "?code=unit&state=" + URLEncoder.encode(query.get("state"), UTF_8));
                var connection = (java.net.HttpURLConnection) target.toURL().openConnection(java.net.Proxy.NO_PROXY);
                connection.setInstanceFollowRedirects(false);
                try { assertTrue(connection.getResponseCode() < 400); } finally { connection.disconnect(); }
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        }

        void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (oauth && path.equals("/.well-known/oauth-authorization-server/mcp")) {
                    send(exchange, 200, Map.of("issuer", endpoint(), "authorization_endpoint", origin + "/authorize",
                            "token_endpoint", origin + "/token", "registration_endpoint", origin + "/register",
                            "token_endpoint_auth_methods_supported", List.of("none")));
                } else if (oauth && path.equals("/register")) {
                    var response = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(exchange.getRequestBody());
                    send(exchange, 201, response.put("client_id", "test-client").put("token_endpoint_auth_method", "none"));
                } else if (oauth && path.equals("/token")) {
                    send(exchange, 200, Map.of("access_token", "unit-bearer", "token_type", "Bearer"));
                } else if (!path.equals("/mcp")) {
                    exchange.sendResponseHeaders(404, -1);
                } else if (oauth && !"Bearer unit-bearer".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                    exchange.sendResponseHeaders(401, -1);
                } else if (!"POST".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1);
                } else {
                    var request = JSON.readTree(exchange.getRequestBody());
                    if (!request.has("id")) {
                        exchange.sendResponseHeaders(202, -1);
                        return;
                    }
                    Object reply = switch (request.path("method").asText()) {
                        case "initialize" -> Map.of("protocolVersion", request.at("/params/protocolVersion").asText(),
                                "capabilities", Map.of("tools", Map.of()), "serverInfo", Map.of("name", "mock", "version", "1"));
                        case "tools/list" -> Map.of("tools", List.of(tool("lookup"), tool("other")));
                        case "tools/call" -> {
                            calls.incrementAndGet();
                            yield Map.of("content", List.of(Map.of("type", "text", "text",
                                    "found " + request.at("/params/arguments/field").asText())));
                        }
                        default -> Map.of();
                    };
                    send(exchange, 200, Map.of("jsonrpc", "2.0", "id", request.path("id"), "result", reply));
                }
            }
        }

        static Object tool(String name) {
            return Map.of("name", name, "description", "Mock tool", "inputSchema", Map.of("type", "object"));
        }

        static void send(HttpExchange exchange, int status, Object body) throws IOException {
            byte[] data = JSON.writeValueAsBytes(body);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, data.length);
            exchange.getResponseBody().write(data);
        }

        @Override public void close() { server.stop(0); }
    }
}
