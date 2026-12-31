package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipFile;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Two native processes, each using only a loopback Responses fixture and a synthetic registration. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class ProjectNativeCodexProbeTest {
    private static final String MODEL = "gpt-5.4";
    private static final String RULES = "Count the edges of the path.";
    private static final String FIRST = "How many edges join three consecutive vertices?";
    private static final String ANSWER = "Two edges.";
    private static final String NEXT = "What if I append one vertex?";
    private static final String FINAL = "Three edges.\n现在有四个顶点。";

    @Test void aReopenedThreadAppendsToTheSameRolloutAndExportsBothTurns(@TempDir Path tmp) throws Exception {
        var game = Files.createDirectory(tmp.resolve("game"));
        var profile = game.resolve("profile");
        var book = new Notebook(game, profile);
        var paper = book.start(book.topics().add("Paths", FIRST).id(), "stable");
        UUID owner = UUID.randomUUID(), request = UUID.randomUUID();
        String token = "synthetic-" + owner;
        var root = ProjectCodex.state(paper.directory()).resolve(owner.toString()).resolve(request.toString());
        var home = root.resolve("codex-home");
        String thread = runTurn(root, token, paper, request, null, FIRST, ANSWER).thread();
        Path source;
        try (var files = Files.walk(home.resolve("sessions"))) {
            var sessions = files.filter(p -> p.getFileName().toString().endsWith(".jsonl")).toList();
            assertEquals(1, sessions.size());
            source = sessions.getFirst();
        }
        assertTrue(source.getFileName().toString().endsWith("-" + thread + ".jsonl"));
        String session = "private/codex/" + home.relativize(source).toString().replace('\\', '/');
        String index = "private/codex/requests/" + request + ".json";
        ProjectCodex.sync(paper.directory(), owner, request);
        byte[] prefix = Files.readAllBytes(source);
        assertArrayEquals(prefix, Files.readAllBytes(paper.directory().resolve(session)));

        UUID next = UUID.randomUUID();
        Files.createDirectory(root.resolveSibling(next.toString()));
        var second = runTurn(root, token, paper, next, thread, NEXT, FINAL);
        assertEquals(thread, second.thread());
        ProjectCodex.followUp(paper.directory(), owner, request, next, UUID.fromString(thread), second.turn());
        String nextIndex = "private/codex/requests/" + next + ".json";
        byte[] complete = Files.readAllBytes(source);
        assertTrue(complete.length > prefix.length);
        assertArrayEquals(prefix, Arrays.copyOf(complete, prefix.length));
        var messages = new ArrayList<String>();
        for (String line : Files.readAllLines(source)) {
            var row = JSON.readTree(line);
            if ("response_item".equals(row.path("type").textValue())) collect(row.path("payload"), messages);
        }
        assertEquals(List.of(FIRST, ANSWER, NEXT, FINAL), messages);
        assertFalse(Files.exists(home.resolve("auth.json")));

        // Export itself must reconcile the second turn with the previously copied first turn.
        var registration = Files.createDirectories(profile.resolve("accounts").resolve(owner.toString()));
        Files.writeString(registration.resolve("synthetic-registration.txt"), token);
        var target = tmp.resolve("handoff.zip");
        PaperProject.preview(book, game, profile, paper).export(target);
        assertEquals(-1L, Files.mismatch(source, paper.directory().resolve(session)));
        try (var archive = new ZipFile(target.toFile())) {
            String base = "paper-" + paper.id() + "/";
            assertArrayEquals(complete, read(archive, base + session));
            var metadata = JSON.readTree(read(archive, base + index));
            assertEquals(request.toString(), metadata.required("requestId").textValue());
            assertEquals(thread, metadata.required("threadId").textValue());
            assertEquals(session, metadata.required("session").textValue());
            var guide = new String(read(archive, base + "private/handoff/README.md"), UTF_8);
            var linked = JSON.readTree(read(archive, base + nextIndex));
            assertEquals(next.toString(), linked.required("requestId").textValue());
            assertEquals(request.toString(), linked.required("firstRequestId").textValue());
            assertEquals(thread, linked.required("threadId").textValue());
            assertEquals(second.turn().toString(), linked.required("turnId").textValue());
            assertEquals(session, linked.required("session").textValue());
            assertTrue(guide.contains("1 份会话文件、2 份请求索引") && guide.contains("private/codex/sessions/"));
            var dialogue = new String(read(archive, base + "private/handoff/dialogue.md"), UTF_8);
            assertTrue(dialogue.contains("](../../" + index + ")"));
            assertTrue(dialogue.contains("](../../" + nextIndex + ")"));
            for (String text : messages) assertTrue(dialogue.contains(text));
            var hashes = new String(read(archive, base + "private/handoff/SHA256SUMS"), UTF_8);
            assertTrue(hashes.contains(StudioReadTools.hash(complete) + "  " + session + "\n"));
            for (var entry : archive.stream().toList()) {
                String name = entry.getName();
                assertTrue(name.startsWith(base), name);
                assertFalse(name.contains(owner.toString()) || name.contains("/accounts/") || name.contains("/paper-runs/")
                        || name.contains("/codex-home/") || name.endsWith("/auth.json"), name);
                if (!entry.isDirectory()) assertFalse(new String(read(archive, name), UTF_8).contains(token), name);
            }
        }
    }

    private record NativeTurn(String thread, UUID turn) { }

    private static NativeTurn runTurn(Path root, String token, Paper paper, UUID request, String prior,
                                       String question, String answer) throws Exception {
        var approved = new ResearchProvider.Request(request, new Message(RULES, question), MODEL, "high", false, false);
        var turn = new ProjectConversation(paper, approved, StudioExecution.Mode.CODEX, 1);
        var posts = new ConcurrentLinkedQueue<JsonNode>();
        var acknowledged = new AtomicReference<NativeTurn>();
        CodexRoundProbeTest.runLocal(root, token, exchange -> {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, CodexWebSearchProbeTest.chatResponse(answer, null, null));
            }
        }, server -> {
            String thread = prior == null ? server.startRoundThread(MODEL, RULES) : server.resumeThread(prior, MODEL);
            acknowledged.set(new NativeTurn(thread, UUID.fromString(server.startTurn(question, "high"))));
            var result = server.awaitCompletion(Duration.ofSeconds(30), _ -> {});
            assertTrue(result.successful());
            assertEquals(answer, result.text());
            turn.received(new ResearchProvider.Result(result.text(), result.searchSources(),
                    result.inputTokens(), result.outputTokens()), false);
        });
        turn.save(null);
        assertEquals(1, posts.size());
        var post = posts.remove();
        assertFalse(post.path("store").asBoolean(true));
        var input = new ArrayList<String>();
        for (var item : post.path("input")) collect(item, input);
        assertEquals(prior == null ? List.of(question) : List.of(FIRST, ANSWER, question), input);
        return acknowledged.get();
    }

    private static void collect(JsonNode item, List<String> messages) {
        String role = item.path("role").asText();
        if (!role.equals("user") && !role.equals("assistant")) return;
        assertEquals(messages.size() % 2 == 0 ? "user" : "assistant", role);
        messages.add(item.at("/content/0/text").textValue());
    }

    private static byte[] read(ZipFile archive, String name) throws IOException {
        var entry = archive.getEntry(name);
        assertNotNull(entry, name);
        try (var input = archive.getInputStream(entry)) {
            return input.readAllBytes();
        }
    }
}
