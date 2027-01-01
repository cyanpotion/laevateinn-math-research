package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexToolBudget;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class AuthorCommandStreamsTest {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final String WAIT = WINDOWS ? "set /p response=" : "read response";
    private static final String THEN = WINDOWS ? "&" : ";";
    private static final String CAT = WINDOWS ? "type " : "cat ";
    private final UUID request = UUID.randomUUID();
    private final String id = UUID.randomUUID().toString();
    @TempDir Path home;
    private Path shelf, paper;
    private ResearchTools tools;

    @BeforeEach void setup() throws IOException {
        shelf = Files.createDirectory(home.resolve("researches"));
        paper = home.resolve("research-workspaces/paper-" + id);
    }

    private PaperWorkspace open() throws Exception {
        var work = PaperWorkspace.author(home, shelf, id, "v1", "scenario", "", () -> true, null);
        work.commandHistory(4, request);
        tools = work.authorTools(false);
        return work;
    }

    private static ObjectNode args() { return JsonNodeFactory.instance.objectNode(); }

    private String call(String name, ObjectNode args) throws Exception {
        return tools.call(UUID.randomUUID().toString(), name, args);
    }

    private String start(String command, String... paths) throws Exception {
        var args = args().put("cmd", command).put("yield_time_ms", 0);
        var outputs = args.putArray("outputs");
        for (String path : paths) outputs.add(path);
        String result = call("exec_command", args);
        assertTrue(result.startsWith("session_id="), result);
        return result.substring("session_id=".length(), result.indexOf('\n'));
    }

    private String complete(String session, String input) throws Exception {
        var body = new StringBuilder();
        for (;;) {
            String frame = call("write_stdin", args().put("session_id", session).put("chars", input)
                    .put("end_input", !input.isEmpty()).put("yield_time_ms", 1000));
            input = "";
            if (!frame.startsWith("session_id=")) return frame + body;
            body.append(frame.substring(frame.indexOf('\n') + 1));
        }
    }

    private List<String> history() throws IOException {
        Path directory = paper.resolve("history/commands/step-4/" + request);
        try (var files = Files.list(directory)) {
            return files.map(path -> {
                try { return Files.readString(path); }
                catch (IOException failure) { throw new AssertionError(failure); }
            }).toList();
        }
    }

    @Test void aSteerYieldsTheSameSilentProcessAndASecondSteerReleasesALongPoll() throws Exception {
        try (var work = open()) {
            String script = WINDOWS ? "wait.cmd" : "wait.sh";
            Files.writeString(paper.resolve(script), WINDOWS
                    ? "@echo off\r\necho once>>starts\r\n:again\r\nif not exist release goto again\r\necho final\r\n"
                    : "echo once >>starts\nwhile [ ! -f release ]; do sleep 0.05; done\necho final\n");
            String command = (WINDOWS ? "call " : "sh ") + script;
            try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var pending = pool.submit(() -> call("run_shell", args().put("command", command)));
                try {
                    while (!Files.exists(paper.resolve("starts")) && !pending.isDone()) Thread.sleep(20);
                    work.playerMessage();
                    var frame = pending.get(4, java.util.concurrent.TimeUnit.SECONDS);
                    assertTrue(frame.startsWith("session_id="), frame);
                    String session = frame.substring("session_id=".length(), frame.indexOf('\n'));
                    var polling = pool.submit(() -> call("write_stdin", args().put("session_id", session)
                            .put("chars", "").put("yield_time_ms", 30_000)));
                    Thread.sleep(250);
                    assertFalse(polling.isDone());
                    work.playerMessage();
                    assertEquals(frame, polling.get(4, java.util.concurrent.TimeUnit.SECONDS));
                    Files.writeString(paper.resolve("release"), "go");
                    assertTrue(complete(session, "").contains("final"));
                    assertEquals(List.of("once"), Files.readAllLines(paper.resolve("starts")));
                    assertEquals(1, history().size());
                    assertTrue(history().getFirst().startsWith("exit=0\nfinal"));
                } finally {
                    Files.writeString(paper.resolve("release"), "go");
                }
            }
        }
    }

    @Test void explicitExperimentOnlyRegistersOnAnActualExitAfterTheSteer() throws Exception {
        try (var work = open()) {
            tools = work.authorTools(true);
            String script = WINDOWS ? "trial.cmd" : "trial.sh";
            Files.writeString(paper.resolve(script), WINDOWS
                    ? "@echo off\r\n:again\r\nif not exist release goto again\r\necho measured\r\n"
                    : "while [ ! -f release ]; do sleep 0.05; done\necho measured\n");
            work.playerMessage();
            String frame = call("run_experiment", args().put("command", (WINDOWS ? "call " : "sh ") + script)
                    .put("source_path", script));
            assertTrue(frame.startsWith("session_id="), frame);
            assertTrue(work.experiments().isEmpty());
            String session = frame.substring("session_id=".length(), frame.indexOf('\n'));
            Files.writeString(paper.resolve("release"), "go");
            assertTrue(complete(session, "").contains("measured"));
            assertEquals(1, work.experiments().size());
            assertTrue(work.experiments().getFirst().result().startsWith("exit=0\nmeasured"));
            assertTrue(complete(session, "").contains("无效"));
            assertEquals(1, work.experiments().size());
        }
    }

    @Test void onlyConflictingOutputsQueueAndCancellingOneDoesNotTouchItsPeers() throws Exception {
        try (var ignored = open()) {
            var definition = tools.definitions().stream().filter(d -> d.name().equals("exec_command"))
                    .findFirst().orElseThrow().inputSchema();
            assertEquals("string", definition.at("/properties/outputs/items/type").textValue());
            String first = start(WAIT, "calculations");
            String peer = start("echo peer-ready" + THEN + WAIT + THEN + "echo peer-end", "other.txt");
            String queued = start("echo resumed" + THEN + "echo mark>>runs.txt",
                    "calculations/record", "runs.txt");
            String cancelled = start("echo unexpected>>runs.txt", "runs.txt");
            String read = start(WAIT + THEN + "echo reader");
            String list = call("list_commands", args());
            for (var active : List.of(first, peer, read)) assertTrue(list.contains(active + " running"), list);
            for (var waiting : List.of(queued, cancelled)) assertTrue(list.contains(waiting + " queued"), list);
            assertFalse(Files.exists(paper.resolve("runs.txt")));
            assertEquals("stopped", call("stop_command", args().put("session_id", cancelled)));
            assertEquals("stopped", call("stop_command", args().put("session_id", first)));
            assertTrue(complete(queued, "").contains("resumed"));
            assertEquals("mark", Files.readString(paper.resolve("runs.txt")).strip());
            assertTrue(complete(peer, "input-only\r\n").contains("peer-end"));
            assertTrue(complete(read, "continue\r\n").contains("reader"));
            assertFalse(call("list_commands", args()).contains("session_id="));
            var records = history();
            assertEquals(3, records.size());
            assertTrue(records.stream().anyMatch(r -> r.contains("peer-ready") && r.contains("peer-end")
                    && !r.contains("resumed") && !r.contains("input-only") && !r.contains("reader")));
        }
    }

    @Test void badOutputsDoNotRunAndNoPendingWriterStartsAtTeardown() throws Exception {
        try (var ignored = open()) {
            for (String path : List.of("", "../other", "/absolute", "a/./b", "a//b", "D:outside")) {
                var args = args().put("cmd", "echo unexpected>marker");
                args.putArray("outputs").add(path);
                assertTrue(call("exec_command", args).contains("参数"));
            }
            start(WAIT, "marker");
            start("echo unexpected>marker", "marker");
        }
        assertFalse(Files.exists(paper.resolve("marker")));
    }

    @Test void queuedWriterStartsAsSoonAsItsPredecessorExitsWithoutConsumingTheReply() throws Exception {
        try (var ignored = open()) {
            String first = start(WAIT + THEN + "echo first", "marker");
            String second = start("echo next>marker", "marker");
            String reply = call("write_stdin", args().put("session_id", first).put("chars", "go\r\n")
                    .put("end_input", true).put("yield_time_ms", 0));
            long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (!Files.isRegularFile(paper.resolve("marker")) && System.nanoTime() < until) Thread.sleep(20);
            assertTrue(Files.isRegularFile(paper.resolve("marker")));
            if (reply.startsWith("session_id=")) reply += complete(first, "");
            assertTrue(reply.contains("first"));
            assertTrue(complete(second, "").startsWith("exit=0"));
        }
    }

    @Test void sensitiveLabelsAndMultilineMaterialDoNotLeakThroughHistory() throws Exception {
        try (var ignored = open()) {
            String source = "ordinary\npassword\n=private-one\naccess_token:\nprivate-two\n"
                    + "-----BEGIN PRIVATE KEY-----\nprivate-three\n-----END PRIVATE KEY-----\nresumed\n";
            Files.writeString(paper.resolve("sample.txt"), source);
            String result = call("run_shell", args().put("command", CAT + "sample.txt"));
            assertTrue(result.startsWith("exit=0\nordinary\n"));
            assertTrue(result.endsWith("resumed\n"));
            assertTrue(result.contains("未回传"));
            assertFalse(result.contains("private-"));
            assertEquals(result, history().getFirst());
        }
    }

    @Test void closingArchivesCompletedUnreadCommandsButNeverStartsWaitingWriters() throws Exception {
        String body = "saved even without a final poll\n" + "𝕏".repeat(50001);
        try (var ignored = open()) {
            Files.writeString(paper.resolve("sample.txt"), body);
            Files.writeString(paper.resolve("wait.cmd"), "@echo off\r\n:spin\r\n"
                    + "if not exist release goto spin\r\ntype sample.txt\r\n");
            String session = start(WINDOWS ? "wait.cmd" : "while [ ! -f release ]; do sleep 0.02; done; cat sample.txt");
            start(WAIT, "marker");
            start("echo unexpected>marker", "marker");
            Files.createFile(paper.resolve("release"));
            long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (!call("list_commands", args()).contains(session + " finished")) {
                if (System.nanoTime() >= until) fail("Command did not finish");
                Thread.sleep(20);
            }
        }
        assertFalse(Files.exists(paper.resolve("marker")));
        assertEquals(List.of("exit=0\n" + body), history());
    }

    @Test void longCommandsUseTemporaryScriptsAndKeepTheOriginalExitStatus() throws Exception {
        try (var ignored = open()) {
            String source = (WINDOWS ? "rem buffer\r\n" : "# buffer\n").repeat(17000)
                    + "echo successful" + THEN + (WINDOWS ? "exit /b 17" : "exit 17");
            String result = call("run_shell", args().put("command", source));
            assertEquals("exit=17\nsuccessful", result.strip());
            try (var files = Files.walk(paper)) {
                assertFalse(files.anyMatch(file -> file.getFileName().toString().startsWith(".research-")));
            }
            assertEquals(1, history().size());
            assertFalse(history().getFirst().contains("buffer"));
        }
    }

    @Test void aLatePollCanRecoverAllScreenedBytesAcrossPagesAndRestart() throws Exception {
        String content = "start\n" + "𝔸".repeat(50001) + "\n" + "密码=hidden\n" + "tail\n";
        String path;
        try (var ignored = open()) {
            Files.writeString(paper.resolve("sample.txt"), content);
            String session = start(WAIT + THEN + CAT + "sample.txt");
            String reply = complete(session, "go\r\n");
            assertTrue(reply.startsWith("exit=0\n"), reply);
            assertTrue(reply.contains("start") && reply.contains("tail"));
            assertFalse(reply.contains("hidden"));
            assertTrue(reply.getBytes(UTF_8).length < CodexToolBudget.TEXT_BYTES);
            path = reply.substring(reply.indexOf("history/commands/"), reply.indexOf(".txt]") + 4);
            assertTrue(Files.isRegularFile(paper.resolve(path)));
            assertTrue(call("run_shell", args().put("command", CAT + "sample.txt")).contains("read_file"));
        }
        try (var ignored = open()) {
            var restored = new StringBuilder();
            long offset = 0;
            for (;;) {
                String page = call("read_file", args().put("path", path).put("offset", offset));
                int marker = page.lastIndexOf("\n[next offset=");
                if (marker == -1) {
                    restored.append(page);
                    break;
                }
                restored.append(page, 0, marker);
                offset = Long.parseLong(page.substring(marker + "\n[next offset=".length(), page.length() - 1));
            }
            var rows = history();
            assertEquals(2, rows.size());
            for (String row : rows) {
                assertEquals(restored.toString(), row);
                assertTrue(row.startsWith("exit=0\nstart\n" + "𝔸".repeat(50001) + "\n"));
                assertTrue(row.endsWith("\ntail\n"));
                assertTrue(row.contains("未回传"));
                assertFalse(row.contains("hidden"));
            }
        }
    }

    @Test void spillWhileAPollIsBehindPreservesPartialCodePointsAndOrdering() throws Exception {
        String text = "a".repeat(65535) + "🙂" + "片段".repeat(100000);
        byte[] bytes = text.getBytes(UTF_8);
        try (var pipe = new CommandPipe(UTF_8)) {
            pipe.append(ByteBuffer.wrap(bytes, 0, 65536));
            pipe.append(ByteBuffer.wrap(bytes, 65536, bytes.length - 65536));
            var out = new StringBuilder();
            while (!pipe.empty()) out.append(pipe.take(true));
            assertEquals(text, out.toString());
        }
    }
}
