package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofExperiment;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ProofExperimentTest {
    private static final String RUN = "run_experiment";
    @TempDir Path root;

    private PaperWorkspace open(PaperWorkspace.Shell shell) throws Exception {
        return PaperWorkspace.initialize(root, "this turn", "", () -> true, shell, () -> {});
    }

    private static ObjectNode args(String command, String path) {
        return JsonNodeFactory.instance.objectNode().put("command", command).put("source_path", path);
    }

    private static String run(ResearchTools tools, String command, String path) throws Exception {
        return tools.call(UUID.randomUUID().toString(), RUN, args(command, path));
    }

    @Test void onlyTheProofTrialGrantOffersAnExplicitTwoStringCommand() throws Exception {
        try (var work = open(command -> fail("Must not start a child"))) {
            assertThrows(IllegalStateException.class, () -> work.authorTools(false));
            for (var tools : List.of(work.tools(), work.tools(true), work.tools(false, true))) {
                assertTrue(tools.definitions().stream().noneMatch(d -> d.name().equals(RUN)));
                assertThrows(IOException.class, () -> run(tools, "echo test", ""));
            }
            var tools = work.tools(true, true);
            var definition = tools.definitions().stream().filter(d -> d.name().equals(RUN)).findFirst().orElseThrow();
            var schema = definition.inputSchema();
            assertFalse(schema.path("additionalProperties").asBoolean(true));
            assertEquals(List.of("command", "source_path"), schema.path("required").valueStream()
                    .map(value -> value.textValue()).toList());
            for (String field : List.of("command", "source_path"))
                assertEquals("string", schema.at("/properties/" + field + "/type").textValue());
            for (var bad : List.of(args("echo test", "").put("dry_run", true), args("echo test", "").putNull("source_path"),
                    args("echo test", "").put("command", 1), JsonNodeFactory.instance.objectNode().put("command", "echo test")))
                assertTrue(tools.call(UUID.randomUUID().toString(), RUN, bad).contains("未执行"));
            assertTrue(work.experiments().isEmpty());
        }
    }

    @Test void failedAndCorrectedRunsKeepSeparateSnapshotsWithoutRerunningOrPublishingDetails() throws Exception {
        var log = new ArrayList<String>();
        String path = "验证.py", source = "print('结果：7')\n", command = "python " + path;
        Files.writeString(root.resolve(path), source);
        var runs = new AtomicInteger();
        var work = open(input -> runs.incrementAndGet() == 1 ? "exit=3\nfirst failure" : "exit=0\n结果：7\n");
        try (work) {
            work.onProofActivity(log::add);
            var tools = work.tools(true, true);
            String first = tools.call("first", RUN, args("echo missing", ""));
            var snapshot = work.experiments();
            assertEquals(List.of(new ProofExperiment("echo missing", "", "", "exit=3\nfirst failure")), snapshot);
            assertEquals(first, snapshot.getFirst().result());
            assertThrows(UnsupportedOperationException.class, snapshot::clear);
            assertThrows(IOException.class, () -> tools.call("first", RUN, args(command, path)));
            String next = run(tools, command, path);
            Files.writeString(root.resolve(path), "print(8)");
            assertEquals(2, runs.get());
            assertEquals(1, snapshot.size());
            assertEquals("exit=0\n结果：7\n", next);
            assertEquals(List.of(snapshot.getFirst(), new ProofExperiment(command, path, source, next)), work.experiments());
            assertTrue(log.getFirst().contains("实验"));
            for (String hidden : List.of(command, path, "结果：7", "echo missing", "first failure")) {
                assertFalse(log.toString().contains(hidden));
                assertFalse(work.experiments().toString().contains(hidden));
            }
        }
        assertTrue(work.experiments().isEmpty());
    }

    @Test void unsafeCommandsAndUnreadableOrSignedSourcesCannotStartAnExperiment() throws Exception {
        Files.writeString(root.resolve("named.py"), "\\affiliation{Sample institution}");
        Files.writeString(root.resolve("mail.py"), "contact@example.test");
        Files.write(root.resolve("bad.py"), new byte[]{(byte) 0xff});
        Files.writeString(root.resolve("binary.py"), "a\0b");
        Files.createDirectories(root.resolve("history/commands"));
        Files.writeString(root.resolve("history/commands/old.txt"), "exit=0\nold result");
        var plain = Files.writeString(root.resolve("plain.py"), "print(9)");
        Files.createLink(root.resolve("alias.py"), plain);
        try (var work = open(command -> fail("Rejected before dispatch"))) {
            var tools = work.tools(true, true);
            for (String bad : List.of("named.py", "mail.py", "bad.py", "binary.py", "../other.py", "alias.py",
                    "request.txt", "history/commands/old.txt", "missing.py", plain.toString(), ".git/config"))
                assertTrue(run(tools, "echo test", bad).contains("未登记"));
            for (String bad : List.of("echo person@example.test", "type C:\\Users\\sample\\file", " ", "echo a\0b",
                    "echo \ud800"))
                assertTrue(run(tools, bad, "").contains("未登记"));
            assertTrue(work.experiments().isEmpty());
        }
    }

    @Test void sourceReplacementAndSameLengthEditsAreRejectedEvenWithRestoredTimestamps() throws Exception {
        Path source = Files.writeString(root.resolve("sample.txt"), "seven");
        var timestamp = Files.getLastModifiedTime(source);
        try (var work = open(command -> {
            if (command.equals("replace")) {
                Files.move(source, root.resolve("old.txt"));
                Files.writeString(source, "eight");
            } else Files.writeString(source, "eight");
            Files.setLastModifiedTime(source, timestamp);
            return "exit=0\nnot evidence";
        })) {
            var tools = work.tools(true, true);
            for (String command : List.of("edit", "replace")) {
                String result = run(tools, command, "sample.txt");
                assertTrue(result.contains("未登记"));
                assertFalse(result.contains("exit=0"));
            }
            assertTrue(work.experiments().isEmpty());
        }
    }

    @Test void incompleteFramesAndPrivateOutputCannotSupplyEvidence() throws Exception {
        var frames = List.of("exit=0 timeout\npartial", "exit=0 truncated\npartial", "session_id=4\nexit=0\n",
                "status unknown", "exit=0", "exit=0\n秘密\0", "exit=0\n\ud800", "exit=0\nsecret@example.test",
                "exit=0\n\\affil{Private}");
        var calls = new AtomicInteger();
        try (var work = open(command -> frames.get(calls.getAndIncrement()))) {
            var tools = work.tools(true, true);
            for (String frame : frames) {
                String result = run(tools, "echo test", "");
                assertTrue(result.contains("未登记"));
                assertFalse(result.contains(frame));
            }
            assertEquals(frames.size(), calls.get());
            assertTrue(work.experiments().isEmpty());
        }
    }

    @Test void interruptedOrRevokedCallsCannotLeaveAResultWhenPermissionReturns() throws Exception {
        var active = new AtomicBoolean(true);
        try (var work = PaperWorkspace.initialize(root, "turn", "", active::get, command -> {
            if (command.equals("pause")) Thread.currentThread().interrupt();
            else active.set(false);
            return "exit=0\nstale";
        }, () -> {})) {
            var tools = work.tools(true, true);
            assertThrows(InterruptedException.class, () -> run(tools, "pause", ""));
            assertThrows(IOException.class, () -> run(tools, "revoke", ""));
            active.set(true);
            assertTrue(work.experiments().isEmpty());
        } finally {
            Thread.interrupted();
        }
    }

    @Test void realAuthorCommandsAndCommandHistoryAreSeparateFromTheTurnEvidence() throws Exception {
        var shelf = Files.createDirectory(root.resolve("researches"));
        var route = new NetworkProxy(Files.createDirectory(root.resolve("profile")));
        String id = UUID.randomUUID().toString();
        boolean windows = java.io.File.separatorChar == '\\';
        String path = windows ? "sample.cmd" : "sample.sh";
        String source = windows ? "@echo distinct-result\r\n" : "echo distinct-result\n";
        String command = (windows ? "call " : "sh ") + path;
        var paper = root.resolve("research-workspaces/paper-" + id);
        var request = UUID.randomUUID();
        try (var work = PaperWorkspace.author(root, shelf, id, "v1", "turn", "", () -> true, route)) {
            work.commandHistory(2, request);
            Files.writeString(paper.resolve(path), source);
            var tools = work.authorTools(false);
            assertFalse(tools.proofSubmission());
            tools.call("shell", "run_shell", JsonNodeFactory.instance.objectNode().put("command", "echo ordinary"));
            var interactive = JsonNodeFactory.instance.objectNode().put("cmd", "echo unrelated").put("yield_time_ms", 1000);
            String frame = tools.call("exec", "exec_command", interactive);
            while (frame.startsWith("session_id=")) {
                String session = frame.substring("session_id=".length(), frame.indexOf('\n'));
                frame = tools.call(UUID.randomUUID().toString(), "write_stdin",
                        JsonNodeFactory.instance.objectNode().put("session_id", session).put("chars", "").put("end_input", true));
            }
            assertTrue(work.experiments().isEmpty());
            String reply = run(tools, command, path);
            assertTrue(reply.startsWith("exit=0\n") && reply.contains("distinct-result"), reply);
            assertEquals(List.of(new ProofExperiment(command, path, source, reply)), work.experiments());
        }
        try (var reopened = PaperWorkspace.author(root, shelf, id, "v1", "new", "", () -> true, route);
             var files = Files.walk(paper.resolve("history/commands"))) {
            assertTrue(reopened.experiments().isEmpty());
            var proof = reopened.authorTools(true);
            assertTrue(proof.proofSubmission());
            var record = "history/experiments/step-2/" + request + "/1.json";
            var text = proof.call("read", "read_file", JsonNodeFactory.instance.objectNode().put("path", record));
            var note = new com.fasterxml.jackson.databind.ObjectMapper().readTree(text);
            assertEquals(command, note.path("command").asText());
            assertEquals(source, note.path("source").asText());
            assertTrue(note.path("result").asText().contains("distinct-result"));
            assertTrue(run(proof, command, record).contains("未登记"));
            assertTrue(reopened.experiments().isEmpty());
            var recorded = files.filter(Files::isRegularFile).toList();
            assertEquals(2, recorded.size());
            for (Path file : recorded) assertFalse(Files.readString(file).contains("distinct-result"));
        }
    }
}
