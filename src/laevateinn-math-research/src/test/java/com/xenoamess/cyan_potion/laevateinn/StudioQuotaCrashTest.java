package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Crash the first desktop after the new owner's POST reaches loopback, before the response. */
@Timeout(180)
class StudioQuotaCrashTest {
    private static final String QUESTION = "How many leaves can a binary tree of height seven have?";
    private record Call(String authorization, String request, JsonNode body) {}
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> release = new CompletableFuture<>();

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            int status = 200;
            String body;
            if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                body = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                        "supported_reasoning_levels":["xhigh"]}]}
                        """;
            } else {
                calls.add(new Call(exchange.getRequestHeaders().getFirst("Authorization"),
                        exchange.getRequestHeaders().getFirst("X-Client-Request-Id"),
                        JSON.readTree(exchange.getRequestBody())));
                if (calls.size() == 2) {
                    release.orTimeout(60, TimeUnit.SECONDS).join();
                    return;
                }
                status = 429;
                body = """
                        {"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"A_ONLY"}}
                        """;
            }
            byte[] bytes = body.getBytes(UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.message));
        var point = JSON.createObjectNode().put("x", control.path("x").intValue()).put("y", control.path("y").intValue());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    @Test void coldRestartCannotReplayAHandoffWhenTheOriginalLoginRecovers(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var roster = SyntheticAccounts.open(profile);
        var a = roster.add("甲");
        var b = roster.add("乙");
        roster.login(a);
        roster.login(b);
        roster.disconnect();
        var root = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(root.resolve("opening.md"), "Check the opening conditions.");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", this::serve);
        server.createContext("/v1/responses", this::serve);
        server.start();
        try {
            int port = server.getAddress().getPort();
            interruptAfterPost(home, port);
            assertEquals(List.of("Bearer synthetic-" + a, "Bearer synthetic-" + b),
                    calls.stream().map(Call::authorization).toList());
            var sent = calls.getLast().body();
            assertTrue(sent.at("/input/0/content").asText().contains(QUESTION));
            assertFalse(sent.has("previous_response_id") || sent.has("thread_id") || sent.has("conversation"));
            assertFalse(sent.toString().contains("A_ONLY") || sent.toString().contains(a.toString()));
            var budget = BudgetLog.load(profile);
            var rows = budget.receipts();
            assertEquals(List.of(a, b), rows.stream().map(r -> r.request().owner().registration()).toList());
            assertEquals(List.of(Outcome.REJECTED, Outcome.UNKNOWN), rows.stream().map(r -> r.usage().outcome()).toList());
            assertNotEquals(rows.getFirst().request().requestId(), rows.getLast().request().requestId());
            assertNull(rows.getLast().reconnectOf());
            assertEquals(rows.stream().map(r -> r.request().requestId()).toList(),
                    calls.stream().map(Call::request).toList());
            var restored = SyntheticAccounts.restore(profile, id -> SyntheticAccounts.Refresh.OK);
            assertTrue(restored.profiles().getFirst().usageLimited());
            restored.resumeAfterUsageCheck(a);
            restored.disconnect();
            for (boolean enabled : List.of(false, true)) {
                SyntheticAccounts.open(profile).setEnabled(b, enabled);
                try (var room = desktop(home, port)) {
                    assertEquals(a, room.advisor.selectedAccount().orElseThrow());
                    assertEquals(enabled, room.advisor.profiles().getLast().availableForNewTask());
                    click(room, "library");
                    click(room, "book_0");
                    click(room, "paper_tools");
                    click(room, "research_record");
                    var run = room.run;
                    assertEquals(enabled ? Status.UNKNOWN : Status.PENDING, run.status());
                    assertNotNull(run.pending());
                    assertEquals(1, run.pending().number());
                    assertEquals(0, run.used());
                    assertTrue(run.unlimited());
                    assertEquals(b, room.consent.binding(run.id()));
                    assertHeld(room);
                    room.editor = (title, text, submit) -> submit.accept(text.replaceFirst("选择=", "选择=保持未知"));
                    click(room, "reconcile");
                    room.tick();
                    assertEquals(Status.UNKNOWN, room.run.status(), room.message);
                    assertEquals(run.pending(), room.run.pending());
                    assertEquals(0, room.run.used());
                    assertHeld(room);
                    assertEquals(b, room.consent.binding(run.id()));
                }
                assertEquals(2, calls.size());
                assertEquals(budget, BudgetLog.load(profile));
            }
        } finally {
            release.complete(null);
            server.stop(0);
        }
    }

    private void interruptAfterPost(Path home, int port) throws Exception {
        Path tmp = Files.createDirectory(home.resolve("first-session"));
        Path log = tmp.resolve("session.log");
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + tmp, "-Dpdfbox.fontcache=" + tmp, "-Djava.awt.headless=true",
                "--enable-native-access=ALL-UNNAMED", "-cp", cp, FirstSession.class.getName(),
                home.toUri().toASCIIString(), Integer.toString(port));
        for (String key : List.of("TEMP", "TMP", "TMPDIR")) command.environment().put(key, tmp.toString());
        var process = command.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
            while (calls.size() < 2 && process.isAlive() && System.nanoTime() < end) Thread.sleep(15);
            var encoding = Charset.forName(System.getProperty("native.encoding", "UTF-8"));
            assertEquals(2, calls.size(), new String(Files.readAllBytes(log), encoding));
            assertTrue(process.isAlive());
            assertTrue(Files.exists(tmp.resolve("approving")), "The new owner sent before confirmation");
        } finally {
            if (process.isAlive()) assertTrue(process.destroyForcibly().waitFor(10, TimeUnit.SECONDS));
            release.complete(null);
        }
    }

    public static final class FirstSession {
        public static void main(String[] args) throws Exception {
            var home = Path.of(URI.create(args[0]));
            try (var room = desktop(home, Integer.parseInt(args[1]))) {
                room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
                room.nativeCapture(() -> fail("Private previews must stay local"));
                click(room, "pool");
                room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", QUESTION));
                click(room, "start");
                assertFalse(room.approval.showing());
                // The pilot releases its grant before the completion callback queues the desktop refresh.
                while (room.researchInProgress() || room.run.status() == Status.READY
                        || room.run.status() == Status.PENDING) {
                    room.tick();
                    Thread.sleep(10);
                }
                assertTrue(room.advisor.profiles().getFirst().usageLimited(), room.message);
                assertEquals(Action.REJECT, room.run.history().getLast().action());
                assertEquals(room.run, room.notebook.run(room.run.id()).orElseThrow());
                var a = room.advisor.profiles().getFirst().id();
                room.advisor.followPriority();
                seed(room);
                click(room, "paper_tools");
                click(room, "research_record");
                click(room, "transfer_open");
                click(room, "transfer_cancel");
                assertFalse(room.researchInProgress());
                assertEquals(a, room.consent.binding(room.run.id()));
                assertEquals(1, BudgetLog.load(room.profile).receipts().size());
                click(room, "transfer_open");
                assertFalse(room.researchInProgress());
                Files.createFile(home.resolve("first-session/approving"));
                click(room, "transfer_confirm");
                while (room.researchInProgress()) {
                    room.tick();
                    Thread.sleep(10);
                }
                fail("Second post did not reach loopback " + room.message);
            }
        }
    }

    private static ResearchSession desktop(Path home, int port) throws IOException {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.remembered(home, profile, port);
        var room = new ResearchSession(home, profile, true, advisor);
        room.accounts.refresh.close();
        assertTrue(advisor.followPriority());
        seed(room);
        return room;
    }

    private static void seed(ResearchSession room) {
        var selected = room.advisor.profiles().stream().filter(row -> row.selected()).findFirst().orElseThrow();
        room.advisor.seedModels(selected, List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
    }

    private static void assertHeld(ResearchSession room) {
        assertFalse(room.researchInProgress());
        var controls = room.state().path("controls").valueStream().map(c -> c.path("id").textValue()).toList();
        assertTrue(controls.contains("reconcile"));
        for (var id : List.of("auto_start", "manual_review", "transfer_open", "transfer_confirm")) {
            assertFalse(controls.contains(id), id);
        }
    }
}
