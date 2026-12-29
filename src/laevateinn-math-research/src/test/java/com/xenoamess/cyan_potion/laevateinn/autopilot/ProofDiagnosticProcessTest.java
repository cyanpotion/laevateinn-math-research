package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class ProofDiagnosticProcessTest {
    private static final String NEXT = "从 Solution.lean 第 2 行补齐 𝑛 的一般式。";
    // A model can quote a real local warning without the toolchain actually being missing.
    private static final String QUOTED = "请在研究记录中固定本篇 Lean 版本。";
    private static final String REPLY = """
            {"status":"INCOMPLETE","summary":"一般式尚未证明。","quote":"尚未证明。",
             "gaps":["%s","%s"],"data":{"claims":[]}}
            """.formatted(NEXT, QUOTED).strip();

    @Test void nextWriterGetsBothDiagnosesButOnlyLocalFindingsGuideTheAssignment(@TempDir Path home)
            throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Identity", "Check reflexivity.");
        String id = book.start(card.id(), "leanprover/lean4:v4.10.0", 1).id();
        book.saveDraft(id, "Identity", "Theorem 1. Each natural number equals itself.\nProof. Reflexivity.");
        book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "核对一般式。"));

        firstAttempt(home, id);
        var reopened = new Notebook(home, profile);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(ResearchRun.Action.RETRY, saved.history().getLast().action(), saved.gaps()::toString);
        var report = saved.history().getLast().report();
        assertTrue(report.receipts().isEmpty());
        assertEquals(1, report.localGaps().size());
        String local = report.localGaps().getFirst();
        assertTrue(local.contains("尚未明确完成全文形式化"));
        assertEquals(List.of(NEXT, QUOTED, local), report.unresolved());

        var retry = new Writer(home, id);
        var transcript = retry.priorContext(4);
        String diagnostics = String.join("\n", report.unresolved());
        assertEquals(diagnostics, transcript.diagnostics());
        var result = retry.run(reopened, reopened.saveRun(id, saved.extend()));
        assertEquals(4, result.step());
        assertEquals(2, result.total());
        assertEquals(ResearchRun.Action.RETRY, result.history().getLast().action(), result.gaps()::toString);
        String input = retry.input;
        assertTrue(input.endsWith(transcript.text()));
        assertTrue(transcript.text().contains(REPLY));
        assertTrue(transcript.feedback(input, report.revision()).endsWith(diagnostics));
        String assignment = input.substring(0, input.length() - transcript.text().length());
        assertTrue(assignment.contains(local));
        assertFalse(assignment.contains(NEXT));
        assertFalse(assignment.contains("上轮未确认本篇 Lean 版本"));
    }

    private static void firstAttempt(Path home, String id) throws Exception {
        // Code sources also work when the tests run under the standalone JUnit launcher.
        var paths = new LinkedHashSet<String>();
        for (Class<?> type : List.of(Writer.class, Notebook.class, JsonProperty.class, JsonParser.class, ObjectMapper.class))
            paths.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        Path tmp = Files.createDirectory(home.resolve("writer"));
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + tmp, "-Djava.awt.headless=true",
                "--enable-native-access=ALL-UNNAMED", "-cp", String.join(File.pathSeparator, paths),
                Writer.class.getName(), home.toUri().toASCIIString(), id);
        for (String name : List.of("TEMP", "TMP", "TMPDIR")) command.environment().put(name, tmp.toString());
        var process = command.directory(tmp.toFile()).inheritIO().start();
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }

    public static final class Writer implements ResearchPilot.Channel {
        private final Path home, profile;
        private final String id;
        private String input;

        private Writer(Path home, String id) {
            this.home = home;
            this.profile = home.resolve("profile");
            this.id = id;
        }

        public static void main(String[] args) throws Exception {
            var writer = new Writer(Path.of(URI.create(args[0])), args[1]);
            var book = new Notebook(writer.home, writer.profile);
            writer.run(book, book.run(writer.id).orElseThrow());
        }

        private ResearchRun run(Notebook book, ResearchRun ready) throws Exception {
            try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(4, new ProofStage()), _ -> {})) {
                return pilot.start(ready, 70, Stage.revisionOf(book, id), this).toCompletableFuture()
                        .get(60, TimeUnit.SECONDS);
            }
        }

        @Override public boolean valid() { return true; }
        @Override public boolean workspaces() { return true; }

        @Override public StageHistory.Transcript priorContext(int step) throws IOException {
            return StageHistory.indexed(profile, id, step, "fixture", "DIRECT");
        }

        @Override public void remember(int step, UUID request, String revision, String text, String evidence)
                throws IOException {
            StageHistory.append(profile, id, step, "fixture", "DIRECT", request.toString(), revision, text, evidence);
        }

        @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                            String revision, boolean proofFiles) {
            if (input != null || step != 4 || !proofFiles || search) throw new AssertionError("Unexpected request");
            input = message.input();
            var files = new ProofSources("theorem Trial.identity (n : Nat) : n = n := by sorry\n", "");
            return new ResearchPilot.Response(REPLY, List.of(), files);
        }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
            throw new AssertionError("An incomplete submission cannot be sent for independent review");
        }
    }
}
