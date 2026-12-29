package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.*;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.*;
import static org.junit.jupiter.api.Assertions.*;

/** A discarded pilot loses all in-memory retries. Only the original paper and profile survive. */
class ProofRestartReuseTest {
    private static final Path HOME = Path.of(".");
    private static final String LOCK = "leanprover/lean4:v4.10.0";
    private static final String CLAIM = "Theorem 1. Each natural number equals itself.";
    private static final String HEAD = "theorem Trial.identity (n : Nat) : n = n := by";
    private static final ProofScratch.Draft DRAFT = new ProofScratch.Draft(HEAD + " sorry\n", HEAD + "\n  rfl\n", """
            [{"line":1,"statement":"%s","target":"Trial.identity","premises":"无","evidenceLine":2}]
            """.formatted(CLAIM));
    @TempDir Path profile;
    private Notebook book;
    private String id, revision;
    private final List<String> sessions = new ArrayList<>();
    private final List<UUID> writers = new ArrayList<>(), readers = new ArrayList<>();
    private int trials;
    private final List<String> checks = new ArrayList<>();

    enum Restart { REJECTED, RECONCILED, CHANGED_SOLUTION, EDIT_DURING_OPINION_SAVE }

    private enum Milestone { WRITTEN, VERIFIED, READER, FINISHED }
    private final LinkedBlockingQueue<Milestone> milestones = new LinkedBlockingQueue<>();

    // The old version lock bypasses real trial tools. Feed a synthetic Lake trace through both
    // the ordinary local evidence checks and the stricter extraction for independent review.
    private LocalProofVerifier.Outcome verify(Path root, Inventory inventory) throws IOException {
        sessions.add(inventory.session());
        byte[] frozen = JSON.writeValueAsBytes(inventory);
        var claim = inventory.claims().getFirst();
        var target = new Target(claim.id(), claim.target(), claim.statementSha256(),
                true, true, true, true, false, List.of(), List.of());
        String manifest = hash(Files.readAllBytes(root.resolve("lean/lake-manifest.json")));
        String question = hash(Files.readAllBytes(root.resolve("lean/Challenge.lean")));
        String answer = hash(Files.readAllBytes(root.resolve("lean/Solution.lean")));
        String config = hash(Files.readAllBytes(root.resolve("lean/comparator.json")));
        var runs = new ArrayList<Run>();
        for (var tool : Tool.values()) {
            boolean lean = tool == Tool.LEAN;
            var inputs = new Inputs(LOCK, manifest, "Challenge", question, "Solution", answer, lean ? "" : config);
            var command = List.of("lake", lean ? "check" : "comparator");
            String output = """
                    lean --version
                    Lean (version 4.10.0, x86_64-unknown-linux-gnu, Release)
                    lake --version
                    Lake version 5.0.0 (Lean version 4.10.0)
                    lean Audit.lean
                    'Trial.identity' does not depend on any axioms
                    %s
                    Resolving dependencies
                    %s
                    Running Lean default kernel on solution
                    Lean default kernel accepts the solution
                    %s
                    """.formatted(String.join(" ", command), lean ? "Building and exporting"
                    : "Building Challenge\nExporting #[Trial.identity] from Challenge\n"
                    + "Building Solution\nExporting #[Trial.identity] from Solution",
                    lean ? "Uses no axioms" : "Your solution is okay!");
            runs.add(new Run(tool, inputs, lean ? "4.10.0" : "5.0.0", "5.0.0", "Linux", "Linux",
                    true, true, true, command, output, 0, false, List.of(target)));
        }
        byte[] replay = JSON.writeValueAsBytes(new Replay(revision, inventory.session(), hash(frozen), runs));
        var checked = Formalization.verify(root, revision, inventory.session(), frozen, replay);
        assertTrue(checked.passed(), checked::report);
        milestones.add(Milestone.VERIFIED);
        return new LocalProofVerifier.Outcome(checked, frozen, replay);
    }

    private ResearchRun run(ResearchRun ready, Restart restart, boolean resumed) throws Exception {
        var scratch = new ProofScratch(profile, id, revision, "fixture", "CODEX");
        String reply = """
                {"status":"COMPLETE","summary":"%s本版全文所有数学结论均已完成形式化证明。",
                 "quote":"本版全文所有数学结论均已完成形式化证明。","gaps":[],"data":{"claims":"@lean/claims.json"}}
                """.formatted(resumed ? "本轮已重新核对。" : "");
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String previousAttempts(int step) throws IOException {
                return StageHistory.read(profile, id, step, "fixture", "CODEX");
            }
            @Override public void remember(int step, UUID request, String current, String text, String evidence)
                    throws IOException {
                StageHistory.append(profile, id, step, "fixture", "CODEX", request.toString(), current, text, evidence);
                if (resumed && restart == Restart.EDIT_DURING_OPINION_SAVE && readers.contains(request)) {
                    var solution = book.store().open(id).directory().resolve("lean/Solution.lean");
                    assertEquals(DRAFT.solution(), Files.readString(solution));
                    var timestamp = Files.getLastModifiedTime(solution);
                    Files.writeString(solution, DRAFT.solution().replace("rfl", "bad"));
                    Files.setLastModifiedTime(solution, timestamp);
                }
            }
            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search,
                                                                int step, String current, boolean proofFiles)
                    throws IOException {
                assertEquals(4, step);
                assertEquals(revision, current);
                assertTrue(proofFiles);
                assertFalse(search);
                writers.add(request);
                if (!resumed) scratch.saveIfUnchanged(null, DRAFT);
                var files = scratch.load().orElseThrow();
                assertEquals(DRAFT, files);
                if (resumed && restart == Restart.CHANGED_SOLUTION) {
                    var changed = new ProofScratch.Draft(files.challenge(), files.solution() + "\n", files.claims());
                    scratch.saveIfUnchanged(files, changed);
                    files = changed;
                }
                milestones.add(Milestone.WRITTEN);
                return new ResearchPilot.Response(reply, List.of(),
                        new ProofSources(files.challenge(), files.solution(), files.claims()));
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (step == 5) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                assertEquals(4, step);
                assertTrue(independent);
                assertFalse(search);
                readers.add(request);
                var packet = JSON.readTree(message.input().substring(message.input().lastIndexOf('\n') + 1));
                assertEquals(reply, packet.required("originalReply").textValue());
                milestones.add(Milestone.READER);
                if (resumed) return ProofVerdictTest.pass(message.input());
                throw new ResearchPilot.Unavailable(restart == Restart.RECONCILED
                        ? ResearchPilot.Delivery.UNKNOWN : ResearchPilot.Delivery.REJECTED);
            }
        };
        try (var pilot = new ResearchPilot(book, HOME, profile, 1,
                Map.of(4, new ProofStage(this::verify), 5, new ReviewStage()), progress -> {
                    if (progress.activity().startsWith("隔离试编解答")) trials++;
                    if (progress.activity().startsWith("本机核验第 ") || progress.activity().startsWith("沿用第 "))
                        checks.add(progress.activity());
                })) {
            // Each phase persists real paper history. Bound stalls between expected callbacks
            // so retries and incidental progress messages cannot keep a stuck pilot alive.
            var expected = !resumed || restart == Restart.CHANGED_SOLUTION
                    ? List.of(Milestone.WRITTEN, Milestone.VERIFIED, Milestone.READER, Milestone.FINISHED)
                    : List.of(Milestone.WRITTEN, Milestone.READER, Milestone.FINISHED);
            var done = pilot.start(ready, 70, revision, channel).toCompletableFuture();
            done.whenComplete((result, failure) -> milestones.add(Milestone.FINISHED));
            for (var next : expected) {
                var actual = milestones.poll(90, TimeUnit.SECONDS);
                if (actual == Milestone.FINISHED && done.isCompletedExceptionally()) done.get();
                assertEquals(next, actual, () -> restart + " resumed=" + resumed + " expected sequence " + expected);
            }
            return done.get();
        }
    }

    private byte[] pin(ResearchRun run) throws IOException {
        var context = new Stage.Context(book, HOME, profile, run, 1, 70, revision);
        assertTrue(ProofStage.current(context));
        return ProfileFiles.read(profile, "proof-checks", key(context) + ".json", 4096).orElseThrow();
    }

    @ParameterizedTest @EnumSource(Restart.class)
    void newWriterAndReaderCanReuseOnlyTheSameCheckedSubmission(Restart restart) throws Exception {
        Path collection = profile.resolve("collection");
        book = new Notebook(HOME, profile, collection);
        id = book.start(book.topics().add("Identity", "Check reflexivity.").id(), LOCK, 1).id();
        book.saveDraft(id, "Identity", CLAIM + "\nProof. By reflexivity.");
        revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "逐项核对全文结论。"));
        var first = run(ready, restart, false);
        assertEquals(1, readers.size());
        assertEquals(1, sessions.size());
        assertEquals(1, trials);
        var original = pin(first);
        book = new Notebook(HOME, profile, collection);
        var saved = book.run(id).orElseThrow();
        assertEquals(first, saved);
        if (restart == Restart.RECONCILED) {
            assertEquals(ResearchRun.Status.UNKNOWN, saved.status());
            saved = book.saveRun(id, saved.interrupted(saved.pending().id(), "确认结果丢失"));
        }
        assertEquals(ResearchRun.Status.BLOCKED, saved.status());
        assertEquals(ResearchRun.Action.INTERRUPT, saved.history().getLast().action());
        assertNull(saved.history().getLast().report());
        assertEquals(1, saved.used());
        assertArrayEquals(original, pin(saved));
        var next = book.saveRun(id, saved.recover().extend());
        var finished = run(next, restart, true);
        assertEquals(2, writers.size());
        assertEquals(2, readers.size());
        var unique = new HashSet<>(writers);
        unique.addAll(readers);
        assertEquals(4, unique.size());
        if (restart == Restart.EDIT_DURING_OPINION_SAVE) {
            assertEquals(1, sessions.size());
            assertEquals(1, trials);
            assertEquals(4, finished.step(), finished.gaps()::toString);
            assertEquals(ResearchRun.Action.INTERRUPT, finished.history().getLast().action());
            assertNull(finished.history().getLast().report());
            assertFalse(ProofStage.current(new Stage.Context(book, HOME, profile, finished, 1, 70, revision)));
            return;
        }
        assertEquals(5, finished.step(), finished.gaps()::toString);
        var passed = finished.history().stream().filter(e -> e.step() == 4 && e.report() != null).toList();
        assertEquals(1, passed.size());
        assertEquals(ResearchRun.Action.PASS, passed.getFirst().action());
        var report = passed.getFirst().report();
        assertTrue(report.gaps(4).isEmpty());
        assertEquals(List.of(sessions.getLast(), sessions.getLast(), readers.getLast().toString()),
                report.receipts().stream().map(StepReport.Receipt::source).toList());
        if (restart == Restart.CHANGED_SOLUTION) {
            assertEquals(2, sessions.size());
            assertNotEquals(sessions.getFirst(), sessions.getLast());
            assertFalse(java.util.Arrays.equals(original, pin(finished)));
        } else {
            assertEquals(1, sessions.size());
            assertArrayEquals(original, pin(finished));
        }
        assertEquals(sessions.size(), trials);
        String fresh = "本机核验第 1 版的 1 项数学结论";
        assertEquals(List.of(fresh, sessions.size() == 2 ? fresh : "沿用第 1 版核验记录，正在独立复核全文和证明"), checks);
    }
}
