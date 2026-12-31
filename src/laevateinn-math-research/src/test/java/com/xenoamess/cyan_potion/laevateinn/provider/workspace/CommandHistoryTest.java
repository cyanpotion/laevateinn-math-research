package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CommandHistoryTest {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    @TempDir Path home;
    private final String id = UUID.randomUUID().toString();
    private final UUID request = UUID.randomUUID();
    private final String archive = "history/commands/step-4/" + request;
    private Path shelf, paper;
    private NetworkProxy proxy;

    @BeforeEach void setup() throws Exception {
        shelf = Files.createDirectory(home.resolve("researches"));
        paper = home.resolve("research-workspaces/paper-" + id);
        proxy = new NetworkProxy(Files.createDirectory(home.resolve("profile")));
    }

    private PaperWorkspace start(String paperId) throws Exception {
        return PaperWorkspace.author(home, shelf, paperId, "v1", "draft", "", () -> true, proxy);
    }

    private static ObjectNode args() { return JsonNodeFactory.instance.objectNode(); }

    private static String call(PaperWorkspace work, String tool, ObjectNode fields) throws Exception {
        return work.tools().call(UUID.randomUUID().toString(), tool, fields);
    }

    private static String run(PaperWorkspace work, String command) throws Exception {
        return call(work, "run_shell", args().put("command", command));
    }

    // Inspect disk directly as well as read_file, which would itself hide a leaked private response.
    private Map<String, String> records() throws IOException {
        var result = new HashMap<String, String>();
        try (var files = Files.walk(paper.resolve(archive))) {
            for (Path file : files.filter(Files::isRegularFile).toList())
                result.put(paper.relativize(file).toString().replace('\\', '/'), Files.readString(file));
        }
        return result;
    }

    @Test void reopenedAuthorCanPageThroughOutputAndExitOnlyInItsOwnPaper() throws Exception {
        String output = "ordinary-start\n" + "sample\n".repeat(1900) + "ordinary-end\n";
        String reply;
        try (var work = start(id)) {
            assertTrue(work.commandHistory(4, request).contains(archive));
            Files.writeString(paper.resolve("command-input.txt"), output);
            reply = run(work, WINDOWS ? "type command-input.txt" : "cat command-input.txt");
            assertTrue(reply.startsWith("exit=0\n"));
            assertTrue(reply.contains("ordinary-end"));
        }
        try (var work = start(id); var other = start(UUID.randomUUID().toString())) {
            var saved = records();
            var entry = saved.entrySet().stream().filter(e -> e.getValue().contains("ordinary-start"))
                    .findFirst().orElseThrow();
            String path = entry.getKey();
            assertTrue(saved.values().stream().noneMatch(text -> text.contains("command-input.txt")));
            assertTrue(entry.getValue().contains(reply.strip()));
            assertTrue(call(work, "list_files", args()).contains(path));
            assertEquals(entry.getValue(), call(work, "read_file", args().put("path", path)));
            String first = call(work, "read_file", args().put("path", path).put("length", 12288));
            String marker = "\n[next offset=12288]";
            assertTrue(first.endsWith(marker));
            String rest = call(work, "read_file", args().put("path", path).put("offset", 12288));
            assertEquals(entry.getValue(), first.substring(0, first.length() - marker.length()) + rest);
            assertFalse(call(other, "list_files", args()).contains(path));
            assertTrue(call(other, "read_file", args().put("path", path)).contains("无法访问"));
        }
    }

    @Test void interactiveOutputSurvivesWithoutCommandInputOrWithheldMaterial() throws Exception {
        try (var work = start(id)) {
            work.commandHistory(4, request);
            String command = WINDOWS ? "echo waiting&set /p COMMAND_ONLY=&echo finished&exit /b 7"
                    : "echo waiting; read -r COMMAND_ONLY; echo finished; exit 7";
            String frame = call(work, "exec_command", args().put("cmd", command).put("yield_time_ms", 0));
            boolean sent = false;
            while (frame.startsWith("session_id=")) {
                String session = frame.substring("session_id=".length(), frame.indexOf('\n'));
                boolean ready = !sent && frame.contains("waiting");
                if (ready) {
                    String busy = call(work, "exec_command", args().put("cmd", "echo blocked-command"));
                    assertTrue(busy.startsWith("session_id=" + session + "\n") && busy.contains("占用"), busy);
                }
                frame = call(work, "write_stdin", args().put("session_id", session)
                        .put("chars", ready ? "stdin-only\n" : "").put("end_input", ready).put("yield_time_ms", 1000));
                sent |= ready;
            }
            assertTrue(sent);
            assertTrue(frame.startsWith("exit=7\n"), frame);
            String withheld = run(work, "echo private-material synthetic@example.test");
            assertTrue(withheld.contains("未回传"), withheld);
        }
        try (var work = start(id)) {
            var saved = records();
            String disk = String.join("\n", saved.values());
            for (String hidden : new String[]{"COMMAND_ONLY", "stdin-only", "blocked-command", "占用", "session_id=",
                    "private-material", "synthetic@example.test"})
                assertFalse(disk.contains(hidden));
            var replay = new StringBuilder();
            for (String path : saved.keySet())
                replay.append(call(work, "read_file", args().put("path", path)));
            assertTrue(replay.toString().contains("waiting"));
            assertTrue(replay.toString().contains("finished"));
            assertTrue(replay.toString().contains("exit=7"));
        }
    }

    @Test void reusingTheRequestAfterRestartDoesNotReplaceTheFirstResult() throws Exception {
        try (var work = start(id)) {
            work.commandHistory(4, request);
            assertTrue(run(work, "echo first-result").contains("first-result"));
        }
        var first = records();
        assertTrue(first.values().stream().anyMatch(text -> text.contains("first-result")));
        try (var work = start(id)) {
            work.commandHistory(4, request);
            assertTrue(run(work, "echo second-result").contains("second-result"));
        }
        var both = records();
        assertTrue(both.entrySet().containsAll(first.entrySet()));
        assertTrue(both.values().stream().anyMatch(text -> text.contains("second-result")));
    }

    @Test void brokenArchiveDoesNotRetryTheCommandOrLoseItsReply() throws Exception {
        try (var work = start(id)) {
            work.commandHistory(4, request);
            run(work, "echo before-damage");
            assertTrue(records().values().stream().anyMatch(text -> text.contains("before-damage")));
            Path history = paper.resolve("history");
            Files.move(history, paper.resolve("old-history"));
            Files.writeString(history, "keep");
            var reply = run(work, WINDOWS ? "echo mark>>runs.txt&echo current-result"
                    : "echo mark >>runs.txt; echo current-result");
            assertTrue(reply.startsWith("exit=0\n"), reply);
            assertTrue(reply.contains("current-result"));
            assertEquals("mark", Files.readString(paper.resolve("runs.txt")).strip());
            assertEquals("keep", Files.readString(history));
        }
    }
}
