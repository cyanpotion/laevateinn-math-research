package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.LoopbackAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.StageReply;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;

/** Exercise the desktop input path without a window, using an unmodified client and synthetic local streams. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class SinglePaperSteeringJourneyTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String QUESTION = "Count the edges of a tree.";
    private static final String DRAFT = "A singleton tree has no edges.";
    private static final String INITIAL = "Check all finite trees.";
    private static final String NOTE = "当前进展如何了";
    private static final String SECOND = "再核对双顶点的情形。";
    private static final String ANSWER = """
            {"status":"COMPLETE","summary":"已核对单个顶点的情形。","quote":"已核对单个顶点的情形。","gaps":[],
             "data":{"claims":[{"line":1,"statement":"A singleton tree has no edges.","target":"Example.singleton","premises":"无","evidenceLine":1}]}}
            """.strip();

    @TempDir Path home;
    private final LinkedBlockingQueue<HttpExchange> requests = new LinkedBlockingQueue<>();

    static Path install(Path home) throws IOException {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"4":["proof.md"]}}
                """);
        Files.writeString(rules.resolve("common.md"), "Read only synthetic examples.");
        Files.writeString(rules.resolve("proof.md"), "SYNTHETIC_PROOF_POLICY");
        Path source = Path.of(System.getProperty("laevateinn.codex.executable"));
        var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
        return Files.copy(source, bin.resolve(java.io.File.separatorChar == '\\' ? "codex.exe" : "codex"));
    }

    @ParameterizedTest(name = "response.completed present = {0}")
    @ValueSource(booleans = {true, false})
    void inFlightInstructionReplacesTheStreamAndDoesNotReplayOnReopen(boolean completed) throws Exception {
        Path installed = install(home);
        // Step four is the first coordinator turn without a mandatory web search.
        Path profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", QUESTION).id(), "", 1).id();
        book.saveDraft(id, 0, "Trees", DRAFT);
        var original = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("initial", INITIAL));
        String revision = Stage.revisionOf(book, id);
        var accounts = SyntheticAccounts.open(profile);
        var owner = accounts.add("offline");
        accounts.login(owner);
        accounts.select(owner);
        runLocal(home.resolve("native"), accounts.accessToken(owner), requests::add, server -> {
            var binding = new LoopbackAdvisor();
            var advisor = binding.open(accounts, owner, installed, book.rules(), server);
            try (var room = new ResearchSession(home, profile, true, advisor)) {
                openDesk(room);
                assertEquals(original, room.run);
                room.budget.save(id, room.budget.template(id).replace("本篇累计请求=不限", "本篇累计请求=1"));
                assertNull(binding.requestId());
                assertTrue(BudgetLog.load(profile).receipts().isEmpty());
                click(room, "auto_start");
                assertFalse(room.approval.showing());
                assertTrue(room.automating(), () -> room.message);
                steer(room, owner, binding, server, completed);
                settle(room);
                assertTrue(server.pendingTurn().isEmpty());
            }

            var saved = book.run(id).orElseThrow();
            assertEquals(4, saved.step());
            assertEquals(1, saved.used());
            assertNull(saved.pending());
            assertEquals(completed ? Status.LIMIT : Status.BLOCKED, saved.status(), () -> saved.history().getLast().action() + " " + saved.gaps());
            assertEquals(completed
                            ? List.of(Action.INSTRUCT, Action.DISPATCH, Action.INSTRUCT, Action.INSTRUCT, Action.INSTRUCT, Action.BLOCK)
                            : List.of(Action.INSTRUCT, Action.DISPATCH, Action.INSTRUCT, Action.INTERRUPT),
                    saved.history().stream().map(ResearchRun.Event::action).toList());
            assertEquals(1, saved.requirementCount());
            assertTrue(saved.history().stream().noneMatch(event -> event.action() == Action.QUARANTINE));
            assertEquals(revision, Stage.revisionOf(book, id));
            assertEquals(1, book.store().open(id).versions().size());
            // Conversation leaves the candidate available. Missing proof sources still block certification.
            assertEquals(completed, ClaimDesk.template(book, id, 1, home, profile).contains("Example.singleton"));

            // The corrected stream and its native retries still belong to one game request.
            var receipts = BudgetLog.load(profile).receipts();
            assertEquals(1, receipts.size());
            assertEquals(BudgetLog.request(owner, id, 4, false, "gpt-5.4", binding.requestId()),
                    receipts.getFirst().request());
            var usage = receipts.getFirst().usage();
            assertEquals(completed ? Outcome.COMPLETED : Outcome.FAILED, usage.outcome());
            if (completed) assertEquals(new Usage(Outcome.COMPLETED, 23, 7), usage);

            var fresh = SyntheticAccounts.open(profile);
            fresh.login(owner);
            fresh.select(owner);
            var next = new LoopbackAdvisor();
            var restored = next.open(fresh, owner, installed, book.rules(), server);
            try (var reopened = new ResearchSession(home, profile, true, restored)) {
                openDesk(reopened);
                reopened.tick();
                assertFalse(reopened.automating());
                assertEquals(saved, reopened.run);
                String timeline = StudioTimeline.report(reopened.run);
                String range = completed ? "第 2 至 3 条" : "第 2 条";
                assertTrue(timeline.contains(range + "  ·  同轮已送达  ·  尚无采纳依据"), timeline);
                assertFalse(timeline.contains(NOTE) || timeline.contains(SECOND) || timeline.contains(INITIAL));
                assertEquals(binding.requestId(), saved.history().getLast().instructionReceipt().coordinator());
                assertEquals(receipts, BudgetLog.load(profile).receipts());
                assertNull(next.requestId());
            }
            assertTrue(requests.isEmpty());
        });
    }

    @org.junit.jupiter.api.Test
    void aProgressQuestionIsAnsweredBeforeTheOriginalSilentCommandIsReleased() throws Exception {
        Path installed = install(home);
        Path profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", QUESTION).id(), "", 1).id();
        book.saveDraft(id, 0, "Trees", DRAFT);
        book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("initial", INITIAL));
        var accounts = SyntheticAccounts.open(profile);
        var owner = accounts.add("offline");
        accounts.login(owner);
        accounts.select(owner);
        runLocal(home.resolve("native"), accounts.accessToken(owner), requests::add, server -> {
            var binding = new LoopbackAdvisor();
            var advisor = binding.open(accounts, owner, installed, book.rules(), server);
            try (var room = new ResearchSession(home, profile, true, advisor)) {
                openDesk(room);
                click(room, "auto_start");
                Path workspace = room.paper.directory().resolve("private/workspace");
                boolean windows = java.io.File.separatorChar == '\\';
                String script = windows ? "check.cmd" : "check.sh";
                try (var first = requests.poll(60, TimeUnit.SECONDS)) {
                    read(first, owner);
                    Files.writeString(workspace.resolve(script), windows
                            ? "@echo off\r\necho once>>starts\r\n:again\r\nif not exist release goto again\r\necho verified\r\n"
                            : "echo once >> starts\nwhile [ ! -f release ]; do sleep 0.05; done\necho verified\n");
                    stream(first, tool("run_shell", JSON.createObjectNode()
                            .put("command", (windows ? "call " : "sh ") + script)));
                }
                try {
                    var started = workspace.resolve("starts");
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (!Files.exists(started) && System.nanoTime() < deadline) Thread.sleep(10);
                    assertTrue(Files.exists(started));
                    room.tick();
                    var active = server.pendingTurn().orElseThrow();
                    click(room, "desk_input");
                    room.chatText(NOTE);
                    room.chatKey(GLFW_KEY_ENTER, 0);
                    String messageId = room.run.openMessages().getFirst().id();
                    String session;
                    try (var wake = requests.poll(6, TimeUnit.SECONDS)) {
                        String payload = read(wake, owner).toString();
                        assertTrue(payload.contains(NOTE) && payload.contains(messageId));
                        var sessionId = java.util.regex.Pattern.compile("session_id=([0-9a-f-]{36})").matcher(payload);
                        assertTrue(sessionId.find(), payload);
                        session = sessionId.group(1);
                        assertTrue(server.canAwait(active));
                        stream(wake, tool("reply_to_player", JSON.createObjectNode().put("message_id", messageId)
                                .put("answer", "本机命令仍在执行，结果尚未核验。").put("quote", "")
                                .put("before", "").put("after", "").put("scope", "")));
                    }
                    try (var follow = requests.poll(15, TimeUnit.SECONDS)) {
                        assertTrue(read(follow, owner).toString().contains("答复已显示"));
                        room.tick();
                        assertTrue(StudioDeskEntries.build(room).stream()
                                .anyMatch(row -> row.text().equals("本机命令仍在执行，结果尚未核验。")));
                        assertEquals(1, room.run.requirementCount());
                        assertTrue(server.canAwait(active));
                        Files.writeString(workspace.resolve("release"), "go");
                        stream(follow, tool("write_stdin", JSON.createObjectNode().put("session_id", session)
                                .put("chars", "").put("end_input", false).put("yield_time_ms", 10_000)));
                    }
                    try (var finished = requests.poll(15, TimeUnit.SECONDS)) {
                        String payload = read(finished, owner).toString();
                        assertTrue(payload.contains("exit=0") && payload.contains("verified"));
                        stream(finished, reply(true));
                    }
                    settle(room);
                    assertEquals(List.of("once"), Files.readAllLines(started));
                    assertEquals(1, BudgetLog.load(profile).receipts().size());
                    assertEquals(Action.BLOCK, book.run(id).orElseThrow().history().getLast().action());
                    assertTrue(requests.isEmpty());
                } finally {
                    Files.writeString(workspace.resolve("release"), "go");
                }
            }
        });
    }

    private static void openDesk(ResearchSession room) {
        room.accounts.refresh.close();
        room.nativeEditor();
        click(room, "library");
        click(room, "book_0");
    }

    static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst().orElse(null);
        assertNotNull(button, () -> id + " on " + room.screen + " " + room.message);
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        if (List.of("auto_start", "desk_input", "desk_resume", "desk_receipt", "desk_retry", "form_confirm").contains(id)
                || id.equals("pause") && StudioConversationDesk.active(room)) {
            assertTrue(button.path("nativeOnly").asBoolean(), id);
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point), id);
            assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)), id);
        }
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> id + " " + room.message);
    }

    private void steer(ResearchSession room, UUID owner, LoopbackAdvisor binding, CodexAppServer server,
                       boolean completed) throws Exception {
        // Opening the installed executable includes verifying the full release digest.
        try (var first = requests.poll(60, TimeUnit.SECONDS)) {
            room.tick();
            assertNotNull(first, () -> room.message + " " + room.run.status() + " " + room.run.gaps());
            var original = read(first, owner);
            // checkPaperRequest verifies the fixed coordinator role before the turn-specific rules and task.
            String developer = original.at("/input/1/content/0/text").textValue();
            String user = original.at("/input/2/content/0/text").textValue();
            checkPaperRequest(home, original, developer, user);
            assertTrue(developer.contains("SYNTHETIC_PROOF_POLICY"));
            assertTrue(user.contains(DRAFT) && user.contains(QUESTION) && user.contains(INITIAL));
            assertFalse(original.toString().contains(NOTE));
            stream(first, partial("old", "OLD_PREVIEW"));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!binding.running() && System.nanoTime() < until) Thread.sleep(10);
            assertTrue(binding.running());
            var active = server.pendingTurn().orElseThrow();

            var pending = room.notebook.run(room.paper.id()).orElseThrow();
            assertEquals(Status.PENDING, pending.status());
            assertEquals(1, pending.pending().instructionCount());
            click(room, "desk_input");
            assertTrue(room.textOpen());
            room.chatText(NOTE);
            assertEquals(pending, room.notebook.run(room.paper.id()).orElseThrow());
            room.chatKey(GLFW_KEY_ENTER, 0);
            var amended = room.notebook.run(room.paper.id()).orElseThrow();
            assertEquals(pending.pending(), amended.pending());
            String instruction = amended.instructions().getLast().id();
            assertTrue(room.deskTimes.containsKey(instruction));
            assertTrue(StudioTimeline.report(amended).contains("第 2 条  ·  同轮送达未知"));
            assertEquals(List.of(INITIAL, NOTE), amended.instructions().stream().map(ResearchRun.Instruction::text).toList());

            String firstMessage = "玩家对话 message_id=" + instruction + "\n" + NOTE;
            // Keep the first stream open. A future workflow round cannot satisfy this assertion.
            JsonNode previous;
            try (var next = requests.poll(15, TimeUnit.SECONDS)) {
                var wire = read(next, owner);
                assertTrue(server.canAwait(active), "The correction must stay on the original native turn");
                checkPaperRequest(home, wire, developer, user, firstMessage);
                assertEquals(original.path("prompt_cache_key"), wire.path("prompt_cache_key"));
                assertFalse(wire.toString().contains("OLD_PREVIEW"));
                // The original response and its replacement are both still open. The desk must
                // refresh from the native acknowledgement alone, without a new workflow event.
                var view = room.conversation.current(room);
                var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (true) {
                    var row = view.rows(room).stream().filter(entry -> entry.id().equals(instruction))
                            .findFirst().orElseThrow();
                    assertFalse(row.title().contains("已回应"));
                    assertTrue(row.replyId().isEmpty());
                    if (row.title().contains("本轮已送达")) break;
                    assertTrue(System.nanoTime() < deadline, row::title);
                    Thread.sleep(10);
                }
                assertEquals(amended, room.notebook.run(room.paper.id()).orElseThrow());
                assertTrue(server.canAwait(active));
                previous = wire.path("input");
                if (completed) {
                    stream(next, partial("partial", "FIRST_CORRECTION_ONLY"));
                    click(room, "desk_input");
                    room.chatText(SECOND);
                    room.chatKey(GLFW_KEY_ENTER, 0);
                    try (var last = requests.poll(15, TimeUnit.SECONDS)) {
                        var twice = read(last, owner);
                        assertTrue(server.canAwait(active));
                        var second = room.notebook.run(room.paper.id()).orElseThrow().instructions().getLast();
                        checkPaperRequest(home, twice, developer, user, firstMessage, "玩家对话 message_id=" + second.id() + "\n" + SECOND);
                        assertFalse(twice.toString().contains("FIRST_CORRECTION_ONLY"));
                        assertEquals(original.path("prompt_cache_key"), twice.path("prompt_cache_key"));
                        assertEquals(SECOND, second.text());
                        long untilBoth = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                        while (view.rows(room).stream().filter(entry -> entry.id().equals(instruction)
                                || entry.id().equals(second.id())).filter(row -> row.title().contains("本轮已送达")
                                && row.replyId().isEmpty()).count() != 2) {
                            assertTrue(System.nanoTime() < untilBoth, "Both live receipts must precede the answer");
                            Thread.sleep(10);
                        }
                        var arguments = JSON.createObjectNode().put("message_id", instruction)
                                .put("answer", "目前在核对第一个例子。").put("quote", "").put("before", "")
                                .put("after", "").put("scope", "");
                        stream(last, tool("reply_to_player", arguments));
                        try (var continued = requests.poll(15, TimeUnit.SECONDS)) {
                            var after = read(continued, owner);
                            assertTrue(after.toString().contains("答复已显示"), after::toString);
                            room.tick();
                            assertTrue(view.rows(room).stream().anyMatch(e -> e.text().equals("目前在核对第一个例子。")));
                            assertTrue(view.rows(room).stream().filter(e -> e.id().equals(instruction))
                                    .anyMatch(e -> e.title().contains("已回应") && !e.replyId().isBlank()));
                            stream(continued, reply(true));
                        }
                    }
                } else stream(next, reply(false));
            }
            if (!completed) truncateRetries(requests, owner, original, previous);
        }
    }

    // Codex 0.180.0 retries a truncated stream five times in the same turn. Each retry
    // retains the corrected input and the preceding finished item, but not the old preview.
    static void truncateRetries(LinkedBlockingQueue<HttpExchange> requests, UUID owner,
                                JsonNode original, JsonNode previous) throws Exception {
        for (int retry = 1; retry <= 5; retry++) {
            try (var next = requests.poll(15, TimeUnit.SECONDS)) {
                assertNotNull(next, "Missing native stream retry " + retry);
                var wire = read(next, owner);
                assertEquals(original.path("prompt_cache_key"), wire.path("prompt_cache_key"));
                assertFalse(wire.toString().contains("OLD_PREVIEW"));
                var input = wire.path("input");
                assertEquals(previous.size() + 1, input.size());
                for (int i = 0; i < previous.size(); i++) assertEquals(previous.get(i), input.get(i));
                var appended = input.get(previous.size());
                assertEquals("assistant", appended.path("role").textValue());
                assertEquals(ANSWER, appended.at("/content/0/text").textValue());
                previous = input;
                stream(next, reply(false));
            }
        }
    }

    private static void settle(ResearchSession room) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (room.automating() && System.nanoTime() < until) {
            room.tick();
            Thread.sleep(10);
        }
        room.tick();
        assertFalse(room.automating(), () -> room.message + " " + room.run.status());
    }

    static JsonNode read(HttpExchange exchange, UUID owner) throws IOException {
        assertNotNull(exchange);
        assertTrue(("Bearer synthetic-" + owner).equals(exchange.getRequestHeaders().getFirst("Authorization")));
        var body = JSON.readTree(exchange.getRequestBody());
        assertFalse(body.hasNonNull("previous_response_id") || body.hasNonNull("conversation"));
        assertFalse(body.toString().contains(owner.toString()));
        assertNotNull(body.path("prompt_cache_key").textValue());
        return body;
    }

    static String partial(String id, String text) throws IOException {
        return """
                data: {"type":"response.created","response":{"id":"resp_%1$s","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_%1$s","role":"assistant","phase":"final_answer","content":[]}}

                data: {"type":"response.output_text.delta","item_id":"msg_%1$s","output_index":0,"content_index":0,"delta":%2$s}

                """.formatted(id, JSON.writeValueAsString(text));
    }

    static String tool(String name, JsonNode args) {
        var call = JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                .put("id", "fc_" + name).put("call_id", "call_" + name).put("name", name)
                .put("arguments", "").put("status", "in_progress");
        return """
                data: {"type":"response.created","response":{"id":"resp_%1$s","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":%2$s}

                data: {"type":"response.output_item.done","output_index":0,"item":%3$s}

                data: {"type":"response.completed","response":{"id":"resp_%1$s","status":"completed","output":[]}}

                """.formatted(name, call, call.deepCopy().put("arguments", args.toString()).put("status", "completed"));
    }

    static String reply(boolean completed) throws IOException {
        StageReply.parse(ANSWER);
        return partial("corrected", ANSWER) + """
                data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_corrected","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":%s}]}}

                """.formatted(JSON.writeValueAsString(ANSWER)) + (completed ? """
                data: {"type":"response.completed","response":{"id":"resp_corrected","status":"completed","output":[],"usage":{"input_tokens":23,"output_tokens":7,"total_tokens":30}}}

                """ : "");
    }
}
