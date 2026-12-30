package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.*;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.*;
import static org.junit.jupiter.api.Assertions.*;

/** A settled objection can exhaust the group before the author gets another turn. */
public final class RetryProofReuseTest {
    private static final Path HOME = Path.of(".");
    private static final String LOCK = "leanprover/lean4:v4.10.0";
    private static final String CLAIM = "Theorem 1. One equals one.";
    private static final String HEAD = "theorem Trial.one : (1 : Nat) = 1 := by";
    private static final String REPLY = """
            {"status":"COMPLETE","summary":"本版全文所有数学结论均已完成形式化证明。",
             "quote":"本版全文所有数学结论均已完成形式化证明。","gaps":[],
             "data":{"claims":[{"line":1,"statement":"%s","target":"Trial.one","premises":"无","evidenceLine":2}]}}
            """.formatted(CLAIM);
    @TempDir Path profile;
    private final List<String> sessions = new ArrayList<>();
    private final List<String> readers = new ArrayList<>();
    private final HashSet<UUID> requests = new HashSet<>();
    private int trials;
    private final List<String> checks = new ArrayList<>();
    private enum Milestone { WRITTEN, VERIFIED, READER, FINISHED }
    private final LinkedBlockingQueue<Milestone> milestones = new LinkedBlockingQueue<>();

    private static ProofSources sources(boolean edit) {
        return new ProofSources(HEAD + " sorry\n", HEAD + (edit ? "\n  exact rfl\n" : "\n  rfl\n"), "");
    }

    // The legacy lock disables native compilation. Both replay readers still verify the synthetic Lake logs.
    private LocalProofVerifier.Outcome verify(Path root, Inventory inventory) throws IOException {
        sessions.add(inventory.session());
        var outcome = replay(root, inventory);
        milestones.add(Milestone.VERIFIED);
        return outcome;
    }

    /** Test fixture for Trial.one with the legacy offline lock. Uses the actual receipt reader. */
    public static ProofStage syntheticStage() {
        return new ProofStage(RetryProofReuseTest::replay);
    }

    private static LocalProofVerifier.Outcome replay(Path root, Inventory inventory) throws IOException {
        var claim = inventory.claims().getFirst();
        var target = new Target(claim.id(), claim.target(), claim.statementSha256(),
                true, true, true, true, false, List.of(), List.of());
        var runs = new ArrayList<Run>();
        for (var tool : Tool.values()) {
            boolean lean = tool == Tool.LEAN;
            var inputs = new Inputs(LOCK, hash(Files.readAllBytes(root.resolve("lean/lake-manifest.json"))),
                    "Challenge", hash(Files.readAllBytes(root.resolve("lean/Challenge.lean"))),
                    "Solution", hash(Files.readAllBytes(root.resolve("lean/Solution.lean"))),
                    lean ? "" : hash(Files.readAllBytes(root.resolve("lean/comparator.json"))));
            var command = List.of("lake", lean ? "check" : "comparator");
            String log = """
                    lean --version
                    Lean (version 4.10.0, x86_64-unknown-linux-gnu, Release)
                    lake --version
                    Lake version 5.0.0 (Lean version 4.10.0)
                    lean Audit.lean
                    'Trial.one' does not depend on any axioms
                    %s
                    Resolving dependencies
                    %s
                    Running Lean default kernel on solution
                    Lean default kernel accepts the solution
                    %s
                    """.formatted(String.join(" ", command), lean ? "Building and exporting"
                    : "Building Challenge\nExporting #[Trial.one] from Challenge\n"
                    + "Building Solution\nExporting #[Trial.one] from Solution",
                    lean ? "Uses no axioms" : "Your solution is okay!");
            runs.add(new Run(tool, inputs, lean ? "4.10.0" : "5.0.0", "5.0.0", "Linux", "Linux",
                    true, true, true, command, log, 0, false, List.of(target)));
        }
        var frozen = JSON.writeValueAsBytes(inventory);
        var replay = JSON.writeValueAsBytes(new Replay(inventory.revision(), inventory.session(), hash(frozen), runs));
        var result = Formalization.verify(root, inventory.revision(), inventory.session(), frozen, replay);
        assertTrue(result.passed(), result::report);
        return new LocalProofVerifier.Outcome(result, frozen, replay);
    }

    private ResearchRun delegate(Notebook book, ResearchRun ready, String revision, boolean edit) throws Exception {
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public ResearchPilot.Response coordinateProof(UUID request, Message message, String current,
                                                                    Consumer<String> activity) {
                assertEquals(revision, current);
                assertTrue(requests.add(request));
                milestones.add(Milestone.WRITTEN);
                var files = sources(edit);
                if (ready.group() > 1) {
                    var run = new ProofExperiment("java Count.java", "Count.java", "class Count {}",
                            "exit=0\nCOUNTS_SECOND_REVIEW");
                    files = new ProofSources(files.challenge(), files.solution(), files.claims(), List.of(run));
                }
                return new ResearchPilot.Response(REPLY, List.of(), files);
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (step == 5) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                assertEquals(4, step);
                assertTrue(independent);
                assertTrue(requests.add(request));
                assertEquals(ready.group() > 1, message.input().contains("COUNTS_SECOND_REVIEW"));
                readers.add(request.toString());
                milestones.add(Milestone.READER);
                return ready.group() == 1
                        ? ProofVerdictTest.reject(message.input(), "coverage", "UNKNOWN", "需再核对正文有无漏项。")
                        : ProofVerdictTest.pass(message.input());
            }
        };
        try (var pilot = new ResearchPilot(book, HOME, profile, 1,
                Map.of(4, new ProofStage(this::verify), 5, new ReviewStage()), progress -> {
                    if (progress.activity().startsWith("隔离试编解答")) trials++;
                    if (progress.activity().startsWith("本机核验第 ") || progress.activity().startsWith("沿用第 "))
                        checks.add(progress.activity());
                })) {
            // Only the unchanged proof in the second group may skip local verification.
            // Bound each wait by the next expected callback, never by activity messages.
            var expected = ready.group() == 1 || edit
                    ? List.of(Milestone.WRITTEN, Milestone.VERIFIED, Milestone.READER, Milestone.FINISHED)
                    : List.of(Milestone.WRITTEN, Milestone.READER, Milestone.FINISHED);
            var done = pilot.start(ready, 70, revision, channel).toCompletableFuture();
            done.whenComplete((result, failure) -> milestones.add(Milestone.FINISHED));
            for (var next : expected) {
                var actual = milestones.poll(90, TimeUnit.SECONDS);
                if (actual == Milestone.FINISHED && done.isCompletedExceptionally()) done.get();
                assertEquals(next, actual, () -> "group=" + ready.group() + " edit=" + edit + " expected " + expected);
            }
            return done.get();
        }
    }

    private List<StepReport.Receipt> recovered(Notebook book, ResearchRun pending) throws IOException {
        var current = pending.pending().revision();
        var context = new Stage.Context(book, HOME, profile, pending, 1, 70, current);
        var answer = new Stage.Answer(JSON.readTree(REPLY).path("data"), "new", false, Instant.EPOCH, Instant.EPOCH,
                false, StepReport.Meaning.COMPLETE, List.of(), sources(false));
        return ProofStage.recoveredChecks(context, answer);
    }

    // Vary one field in a proposed next reservation without writing a different history to disk.
    private void checkBindings(Notebook book, ResearchRun ready, ResearchRun saved, String file, byte[] pin)
            throws IOException {
        var rejected = saved.history().getLast();
        var report = rejected.report();
        var revision = report.revision();
        var policy = rejected.attempt().rulesVersion();
        var next = saved.extend();
        var pending = next.dispatch(revision, policy);
        assertEquals(2, recovered(book, pending).size());
        assertTrue(recovered(book, next.instruct("new", "重新核对。").dispatch(revision, policy)).isEmpty());
        assertTrue(recovered(book, next.dispatch("revised", policy)).isEmpty());
        assertTrue(recovered(book, next.dispatch(revision, "other-rules")).isEmpty());

        var previous = ready.dispatch(revision, policy);
        assertEquals(rejected.attempt(), previous.pending());
        var original = report.receipts().getFirst();
        var otherReader = new StepReport.Receipt(original.check(), revision, UUID.randomUUID().toString(), original.location());
        for (var receipts : List.of(List.<StepReport.Receipt>of(), List.of(otherReader))) {
            var unbound = new StepReport(revision, report.reply(), report.meaning(), report.quote(),
                    report.unresolved(), receipts, report.localGapCount());
            var replay = previous.finish(previous.pending().id(), unbound).extend().dispatch(revision, policy);
            assertTrue(recovered(book, replay).isEmpty());
        }
        // The JSON still represents a passing local run. Its bytes differ from the reader's pin.
        var altered = Arrays.copyOf(pin, pin.length + 1);
        altered[pin.length] = '\n';
        ProfileFiles.write(profile, "proof-checks", file, altered);
        try {
            assertTrue(ProofStage.current(new Stage.Context(book, HOME, profile, pending, 1, 70, revision)));
            assertTrue(recovered(book, pending).isEmpty());
        } finally {
            ProfileFiles.write(profile, "proof-checks", file, pin);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void settledObjectionAcrossGroupsNeedsFreshOpinionsAndOnlyChecksChangedProofs(boolean edit) throws Exception {
        var collection = profile.resolve("collection");
        var book = new Notebook(HOME, profile, collection);
        var id = book.start(book.topics().add("One", "Prove reflexivity.").id(), LOCK, 1).id();
        book.saveDraft(id, "One", CLAIM + "\nProof. By reflexivity.");
        var revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "逐项核对全文结论。"));
        var first = delegate(book, ready, revision, false);
        assertEquals(ResearchRun.Status.LIMIT, first.status(), first.gaps()::toString);
        var rejected = first.history().getLast();
        assertEquals(ResearchRun.Action.RETRY, rejected.action());
        assertTrue(rejected.report().localGaps().stream().anyMatch(g -> g.contains("需再核对正文有无漏项。")));
        assertEquals(List.of(StepReport.Check.COMMIT), rejected.report().receipts().stream()
                .map(StepReport.Receipt::check).toList());
        assertEquals(readers.getFirst(), rejected.report().receipts().getFirst().source());
        assertEquals(1, sessions.size());
        assertEquals(1, trials);
        var reopened = new Notebook(HOME, profile, collection);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(first, saved);
        var context = new Stage.Context(reopened, HOME, profile, saved, 1, 70, revision);
        assertTrue(ProofStage.current(context));
        String file = key(context) + ".json";
        var pin = ProfileFiles.read(profile, "proof-checks", file, 4096).orElseThrow();
        if (!edit) checkBindings(reopened, ready, saved, file, pin);
        var next = reopened.saveRun(id, saved.extend());
        var finished = delegate(reopened, next, revision, edit);
        assertEquals(5, finished.step(), finished.gaps()::toString);
        assertEquals(4, requests.size());
        assertEquals(2, readers.size());
        var passed = finished.history().stream().filter(e -> e.action() == ResearchRun.Action.PASS).findFirst().orElseThrow();
        assertEquals(2, passed.group());
        var report = passed.report();
        assertTrue(report.gaps(4).isEmpty());
        assertEquals(List.of(sessions.getLast()), report.receipts().stream()
                .filter(r -> r.check() == StepReport.Check.LOCAL_PROOFS).map(StepReport.Receipt::source).toList());
        assertEquals(readers.getLast(), report.receipts().getLast().source());
        assertEquals(edit ? 2 : 1, sessions.size());
        assertEquals(sessions.size(), trials);
        String fresh = "本机核验第 1 版的 1 项数学结论";
        assertEquals(List.of(fresh, sessions.size() == 2 ? fresh : "沿用第 1 版核验记录，正在独立复核全文和证明"), checks);
        var review = new Stage.Context(reopened, HOME, profile, finished, 1, 70, revision);
        assertTrue(ProofStage.current(review));
        assertTrue(ReviewStage.proofs(review, new ArrayList<>()));
        assertEquals(!edit, Arrays.equals(pin, ProfileFiles.read(profile, "proof-checks", file, 4096).orElseThrow()));
    }
}
