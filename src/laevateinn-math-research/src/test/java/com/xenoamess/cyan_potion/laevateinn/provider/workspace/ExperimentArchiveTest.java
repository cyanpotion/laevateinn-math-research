package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
class ExperimentArchiveTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final String SCRIPT = WINDOWS ? "probe.cmd" : "probe.sh";
    private static final String RUN = (WINDOWS ? "call " : "sh ") + SCRIPT;
    private static final String SOURCE = WINDOWS
            ? "@echo off\r\necho once>>invocations.txt\r\necho measured\r\nexit /b 17\r\n"
            : "echo once >> invocations.txt\necho measured\nexit 17\n";

    @TempDir Path home;
    private Path shelf, paper, notes;
    private final String id = UUID.randomUUID().toString();
    private final UUID request = UUID.randomUUID();

    @BeforeEach void setup() throws Exception {
        shelf = Files.createDirectory(home.resolve("researches"));
        paper = home.resolve("research-workspaces/paper-" + id);
        notes = paper.resolve("history/experiments/step-4/" + request);
    }

    private PaperWorkspace open() throws Exception {
        var work = PaperWorkspace.author(home, shelf, id, "v1", "turn", "", () -> true, null);
        work.commandHistory(4, request);
        return work;
    }

    private static String hash(String data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data.getBytes(UTF_8)));
    }

    private static String execute(ResearchTools tools, String input) throws Exception {
        String frame = tools.call("exec", "exec_command", JSON.createObjectNode().put("cmd", RUN).put("yield_time_ms", 0));
        int poll = 0;
        while (frame.startsWith("session_id=")) {
            String id = frame.substring("session_id=".length(), frame.indexOf('\n'));
            frame = tools.call("poll-" + poll++, "write_stdin", JSON.createObjectNode()
                    .put("session_id", id).put("chars", input).put("yield_time_ms", 1000));
            input = "";
        }
        return frame;
    }

    @Test void commandHistoryCanReplayTheInputsOfAFailedScriptWithoutExecutingItAgainOrSubmittingIt() throws Exception {
        String result;
        try (var work = open()) {
            var tools = work.authorTools(true);
            Files.writeString(paper.resolve(SCRIPT), SOURCE);
            var arguments = JSON.createObjectNode().put("command", RUN);
            result = tools.call("once", "run_shell", arguments);
            assertTrue(result.startsWith("exit=17\nmeasured"), result);
            assertThrows(IOException.class, () -> tools.call("once", "run_shell", arguments));
            assertTrue(work.experiments().isEmpty());
        }
        Files.delete(paper.resolve(SCRIPT));
        try (var work = open(); var files = Files.list(notes)) {
            var entries = files.toList();
            assertEquals(1, entries.size());
            var path = paper.relativize(entries.getFirst()).toString().replace('\\', '/');
            var tools = work.authorTools(false);
            String raw = tools.call("read", "read_file", JSON.createObjectNode().put("path", path));
            JsonNode note = JSON.readTree(raw);
            assertTrue(note.path("automatic").booleanValue());
            assertEquals("failed", note.path("status").textValue());
            assertEquals(17, note.path("exit_code").intValue());
            assertEquals(SCRIPT, note.path("source_path").textValue());
            assertEquals(SOURCE, note.path("source").textValue());
            assertEquals(RUN, note.path("command").textValue());
            assertEquals(result, note.path("result").textValue());
            assertEquals(hash(SOURCE), note.path("source_sha256").textValue());
            assertEquals(hash(RUN + "\0" + SCRIPT + "\0" + SOURCE), note.path("input_sha256").textValue());
            assertEquals(hash(RUN), note.path("command_sha256").textValue());
            assertEquals(hash(result.substring(result.indexOf('\n') + 1)), note.path("output_sha256").textValue());
            assertEquals(result, Files.readString(paper.resolve(note.path("output_path").textValue())));
            assertEquals(hash(note.get("environment").toString()), note.path("environment_sha256").textValue());
            assertEquals(WINDOWS ? "cmd.exe" : "/bin/sh", note.at("/environment/shell").textValue());
            assertFalse(raw.contains(home.toString()));
            assertTrue(work.experiments().isEmpty());
            assertEquals(List.of("once"), Files.readAllLines(paper.resolve("invocations.txt")));
        }
    }

    @Test void interactiveExitIsCapturedOnceAndOnlyExplicitExperimentEntersReview() throws Exception {
        try (var work = open()) {
            var tools = work.authorTools(true);
            Files.writeString(paper.resolve(SCRIPT), WINDOWS ? "@echo computed\r\n" : "echo computed\n");
            assertTrue(execute(tools, "").startsWith("exit=0"));
            assertTrue(work.experiments().isEmpty());
            assertTrue(tools.call("register", "run_experiment", JSON.createObjectNode()
                    .put("command", RUN).put("source_path", SCRIPT)).contains("computed"));
            assertEquals(1, work.experiments().size());
            try (var files = Files.list(notes)) {
                var entries = files.toList();
                assertEquals(2, entries.size());
                for (Path path : entries) {
                    var note = JSON.readTree(Files.readString(path));
                    boolean explicit = path.endsWith("1.json");
                    assertEquals(explicit ? "run_experiment" : "exec_command", note.path("tool").textValue());
                    assertEquals(!explicit, note.path("automatic").booleanValue());
                    assertEquals("succeeded", note.path("status").textValue());
                }
            }
        }
    }

    @Test void commandsStillRunWhenScriptIsPrivateInputIsInteractiveOrOutputIsIncomplete() throws Exception {
        try (var work = open()) {
            var tools = work.authorTools(false);
            Path script = paper.resolve(SCRIPT);
            Files.writeString(script, WINDOWS ? "@rem private@example.test\r\n@echo done\r\n"
                    : "# private@example.test\necho done\n");
            assertTrue(tools.call("private", "run_shell", JSON.createObjectNode().put("command", RUN)).contains("done"));
            Files.writeString(paper.resolve("output.txt"), "not-for-sharing@example.test\n");
            Files.writeString(script, WINDOWS ? "@type output.txt\r\n" : "cat output.txt\n");
            assertTrue(tools.call("filtered", "run_shell", JSON.createObjectNode().put("command", RUN)).contains("未回传"));
            Files.writeString(paper.resolve("output.txt"), "中".repeat(22000) + "\n\\affiliation{Institution}\n");
            assertTrue(tools.call("metadata", "run_shell", JSON.createObjectNode().put("command", RUN)).contains("read_file"));
            Files.writeString(script, WINDOWS ? "@echo off\r\nset /p answer=\r\necho done\r\n"
                    : "read value\necho done\n");
            assertTrue(execute(tools, "input-only\r\n").startsWith("exit=0"));
            Files.writeString(script, WINDOWS ? "@echo changed>probe.cmd\r\n" : "echo changed > probe.sh\n");
            tools.call("self-changing", "run_shell", JSON.createObjectNode().put("command", RUN));
            assertEquals("changed", Files.readString(script).strip());
            assertFalse(Files.exists(notes));
            assertTrue(work.experiments().isEmpty());
        }
    }

    @Test void ambiguousCommandsAreNotPresentedAsReproducibleScriptRuns() {
        assertEquals("checks/count.py", ExperimentArchive.script("python3 -B ./checks/count.py --seed 19"));
        assertEquals("sample script.py", ExperimentArchive.script("python \"sample script.py\""));
        assertEquals("test.jl", ExperimentArchive.script("julia \"test.jl\""));
        for (String command : List.of("python ../s.py", "python /home/s.py", "python -c 'print(1)'",
                "python s.py | tee log", "python s.py > out", "python s.py && echo more",
                "python s.py --token alternate", "python s.py\npython s.py", "cat notes.txt", "python .hidden/s.py"))
            assertNull(ExperimentArchive.script(command), command);
    }

    @Test void largeOutputUsesTheExistingCommandLogAndAHashOfTheFullOutput() throws Exception {
        String text = "begin\n" + "𝕏".repeat(30000) + "\nend\n";
        try (var work = open()) {
            Files.writeString(paper.resolve(SCRIPT), WINDOWS ? "@type data.txt\r\n" : "cat data.txt\n");
            Files.writeString(paper.resolve("data.txt"), text);
            String result = work.authorTools(true).call("long", "run_shell", JSON.createObjectNode().put("command", RUN));
            assertTrue(result.contains("read_file"), result);
            try (var files = Files.list(notes)) {
                var note = JSON.readTree(Files.readString(files.findFirst().orElseThrow()));
                assertFalse(note.has("result"));
                assertEquals(hash(text), note.path("output_sha256").textValue());
                String path = note.path("output_path").textValue();
                assertTrue(result.contains(path));
                assertEquals("exit=0\n" + text, Files.readString(paper.resolve(path)));
            }
            assertTrue(work.experiments().isEmpty());
        }
    }
}
