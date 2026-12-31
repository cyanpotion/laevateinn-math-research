package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** The first JVM ends with a rejected chat turn. Only the synthetic registration directory survives. */
class StudioRestoredPriorityTest {
    private static final String MODELS = """
            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list"}]}
            """;
    private static final String LIMITED = """
            data: {"type":"error","code":"subscription_sharing_usage_limit_exceeded"}

            """;
    private static final String COMPLETED = """
            data: {"type":"response.completed","response":{"status":"completed","output":[
            data: {"type":"message","role":"assistant","status":"completed","content":[
            data: {"type":"output_text","text":"%s"}]}]}}

            """;

    private record Request(String owner, JsonNode body) {
        @Override public String toString() { return "Synthetic request"; }
    }

    @Test @Timeout(120)
    void pausedOwnerCannotBeReplayedOnTheDisabledBackupAfterAColdStart(@TempDir Path home) throws Exception {
        Path profile = home.resolve("profile");
        var roster = SyntheticAccounts.open(profile);
        UUID backup = roster.add("备用");
        UUID owner = roster.add("首选");
        roster.login(backup);
        roster.login(owner);
        roster.move(owner, 0);
        roster.setEnabled(backup, false);
        roster.disconnect();

        var catalogs = new CopyOnWriteArrayList<String>();
        var requests = new CopyOnWriteArrayList<Request>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                var authorization = exchange.getRequestHeaders().get("Authorization");
                String account = List.of("Bearer synthetic-" + owner).equals(authorization) ? "owner"
                        : List.of("Bearer synthetic-" + backup).equals(authorization) ? "backup" : "unknown";
                String result;
                if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                    catalogs.add(account);
                    result = MODELS;
                } else {
                    requests.add(new Request(account, JSON.readTree(exchange.getRequestBody())));
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    result = requests.size() == 2 ? LIMITED : COMPLETED.formatted(account + "-reply");
                }
                byte[] bytes = result.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        int port = server.getAddress().getPort();
        try {
            firstJvm(home, port);
            assertEquals(List.of("owner", "owner"), requests.stream().map(Request::owner).toList());
            assertEquals(List.of("owner-only"), text(requests.getFirst()));
            assertEquals(List.of("owner-only", "owner-reply", "paused-draft"), text(requests.getLast()));
            assertFalse(catalogs.isEmpty());
            assertTrue(catalogs.stream().allMatch("owner"::equals));
            catalogs.clear();

            try (var advisor = SyntheticAdvisor.remembered(home, profile, port);
                 var room = new ResearchSession(home, profile, false, advisor)) {
                click(room, "settings", "accounts");
                var rows = advisor.profiles();
                assertEquals(List.of(owner, backup), rows.stream().map(Profile::id).toList());
                assertTrue(advisor.remembered(owner) && advisor.remembered(backup));
                assertEquals(rows.getFirst().identity(), rows.getLast().identity());
                assertTrue(rows.getFirst().usageLimited());
                assertFalse(rows.getLast().enabled());
                assertTrue(catalogs.isEmpty());
                assertEquals(2, requests.size());

                click(room, "account_toggle_1");
                await(room, () -> advisor.selectedAccount().filter(backup::equals).isPresent()
                        && !advisor.listModels().isEmpty());
                assertTrue(advisor.profiles().getFirst().usageLimited());
                assertEquals(List.of("backup"), catalogs);
                assertEquals(2, requests.size());
                click(room, "chat");
                assertTrue(room.chat.input.text().isEmpty());
                assertTrue(room.chat.dialogue.context().isEmpty());
                assertTrue(room.approval.usageKnown());
                room.chatText("backup-only");
                click(room, "chat_send");
                assertEquals(3, requests.size());
                var next = requests.getLast();
                assertEquals("backup", next.owner());
                assertEquals(List.of("backup-only"), text(next));
                for (String field : List.of("thread_id", "conversation", "previous_response_id", "session_id"))
                    assertFalse(next.body().has(field));
                for (String value : List.of("owner-only", "owner-reply", "paused-draft", owner.toString()))
                    assertFalse(next.body().toString().contains(value));
                assertFalse(room.state().toString().contains("synthetic-"));
                assertTrue(requests.stream().noneMatch(r -> r.body().toString().contains("synthetic-")));
                assertEquals(List.of("backup"), catalogs);
            }
        } finally {
            server.stop(0);
        }
    }

    private static List<String> text(Request request) {
        return request.body().path("input").valueStream().map(n -> n.path("content").textValue()).toList();
    }

    private static void firstJvm(Path home, int port) throws Exception {
        Path tmp = Files.createDirectory(home.resolve("first"));
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + tmp, "-Dpdfbox.fontcache=" + tmp,
                "-Djava.awt.headless=true", "--enable-native-access=ALL-UNNAMED", "-cp", cp,
                FirstDesktop.class.getName(), home.toUri().toASCIIString(), Integer.toString(port));
        var env = process.environment();
        String root = env.get("SystemRoot");
        env.clear();
        if (root != null) env.put("SystemRoot", root);
        for (String key : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "TMPDIR"))
            env.put(key, tmp.toString());
        var log = tmp.resolve("desktop.log");
        var child = process.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(60, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue(), "First desktop failed");
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
    }

    public static final class FirstDesktop {
        public static void main(String[] args) throws Exception {
            Path home = Path.of(URI.create(args[0]));
            Path profile = home.resolve("profile");
            try (var advisor = SyntheticAdvisor.remembered(home, profile, Integer.parseInt(args[1]));
                 var room = new ResearchSession(home, profile, false, advisor)) {
                room.execution.saveAll(StudioExecution.Mode.DIRECT);
                click(room, "settings", "accounts");
                await(room, () -> !advisor.listModels().isEmpty());
                assertEquals(advisor.profiles().getFirst().id(), advisor.selectedAccount().orElseThrow());
                click(room, "chat", "chat_new");
                room.chatText("owner-only");
                click(room, "chat_send");
                assertTrue(room.approval.showing());
                assertTrue(room.chat.dialogue.context().isEmpty());
                click(room, "approval_confirm");
                assertEquals(1, room.chat.dialogue.context().size());
                room.chatText("paused-draft");
                click(room, "chat_send");
                await(room, advisor::usageLimited);
                assertEquals("paused-draft", room.chat.input.text());
                assertEquals(1, room.chat.dialogue.context().size());
            }
        }
    }

    private static void click(ResearchSession room, String... ids) throws InterruptedException {
        for (String id : ids) {
            var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
            var point = JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
            assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
            await(room, () -> room.progress.isEmpty() && !room.accounts.saving() && !room.chat.busy());
        }
    }

    private static void await(ResearchSession room, BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        fail("Account state did not settle on " + room.screen);
    }
}
