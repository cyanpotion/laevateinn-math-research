package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofSources;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofVerdictTest;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
final class ProofReuseLedgerTest {
    private static final Path GAME = Path.of(".");
    private static final String LOCK = "leanprover/lean4:v4.37.1";
    private static final String FIRST = "Theorem 1. Every natural number equals itself.";
    private static final String SECOND = "Theorem 2. Adding zero on the right preserves every natural number.";
    private static final String REPLY = """
            {"status":"COMPLETE","summary":"本版全文所有数学结论均已完成形式化证明。",
             "quote":"本版全文所有数学结论均已完成形式化证明。","gaps":[],"data":{"claims":[
             {"line":1,"statement":"%s","target":"Trial.self","premises":"无","evidenceLine":2},
             {"line":3,"statement":"%s","target":"Trial.addZero","premises":"无","evidenceLine":4}]}}
            """.formatted(FIRST, SECOND);
    private static final String SOLUTION = """
            theorem Trial.self (n : Nat) : n = n := by
              rfl
            theorem Trial.addZero (n : Nat) : n + 0 = n := by
              exact Nat.add_zero n
            """;
    private static final String CHALLENGE = SOLUTION.replace("  rfl", "  sorry").replace("  exact Nat.add_zero n", "  sorry");

    // WindowsVerifier creates one fresh AppContainer directory per command. Count outside its
    // receipt, since rereading a cached nine-command receipt does not mean nine launches.
    private record Ledger(Path directory, WatchService watcher) {
        int count() throws IOException, InterruptedException {
            // A marker in the same event stream also makes an empty interval observable.
            var end = Files.createTempFile(directory, "boundary", ".tmp").getFileName();
            int count = 0;
            while (true) {
                var key = watcher.poll(10, TimeUnit.SECONDS);
                assertNotNull(key, "Missing workspace event boundary");
                var events = key.pollEvents();
                assertTrue(key.reset());
                for (var event : events) {
                    assertEquals(ENTRY_CREATE, event.kind());
                    if (end.equals(event.context())) return count;
                    if (event.context().toString().startsWith("research.")) count += event.count();
                }
            }
        }
    }

    // Wait for each observed interval of at most six native commands. A chatty worker
    // cannot extend the deadline with status updates, and a failed pilot wakes us too.
    private static ResearchRun awaitReplay(CompletableFuture<ResearchRun> result, LinkedBlockingQueue<Integer> counts)
            throws InterruptedException {
        var phases = List.of("trial", "first compile", "first audit", "identical retry",
                "edited compile", "edited audit", "review handoff");
        var observed = new ArrayList<Integer>();
        result.whenComplete((run, failure) -> counts.add(-1));
        for (var phase : phases) {
            long start = System.nanoTime();
            var launches = counts.poll(6, TimeUnit.MINUTES);
            assertNotNull(launches, () -> "No progress during " + phase + ", prior intervals: " + observed);
            if (launches == -1) {
                var stopped = result.join();
                assertEquals(5, stopped.step(), stopped.gaps()::toString);
                assertEquals(List.of(1, 3, 6, 0, 3, 6), observed);
                return stopped;
            }
            observed.add(launches);
            System.out.printf("ProofReuseLedger %s, %d launches, %d ms%n", phase, launches,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }
        return fail("Unexpected extra verification interval: " + observed);
    }

    @Test void identicalRetryAndReopenLaunchNothingButOneEditedProofRequiresFullReplay(@TempDir Path home)
            throws Exception {
        Path profile = home.resolve("profile"), collection = home.resolve("papers");
        var book = new Notebook(GAME, profile, collection);
        String id = book.start(book.topics().add("Addition", "Verify two identities.").id(), LOCK, 3).id();
        book.saveDraft(id, "Addition", FIRST + "\nProof. By reflexivity.\n" + SECOND + "\nProof. By definition.");
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 3).instruct("all", "核对两项证明。"));
        String revision = Stage.revisionOf(book, id);
        var scratch = Files.createDirectory(home.resolve("workspaces"));
        var observations = new ArrayList<JsonNode>();
        var counts = new LinkedBlockingQueue<Integer>();
        String temp = System.setProperty("java.io.tmpdir", scratch.toString());
        String root = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try (var watcher = scratch.getFileSystem().newWatchService()) {
            scratch.register(watcher, ENTRY_CREATE);
            var ledger = new Ledger(scratch, watcher);
            var channel = new ResearchPilot.Channel() {
                @Override public boolean valid() { return true; }
                @Override public boolean workspaces() { return true; }
                @Override public ResearchPilot.Response coordinateProof(UUID request, Message message, String current,
                                                                       Consumer<String> activity)
                        throws IOException, InterruptedException {
                    assertEquals(revision, current);
                    if (observations.isEmpty()) {
                        try (var work = PaperWorkspace.open(scratch, message.input(), LOCK, this::valid)) {
                            work.restore(new ProofScratch.Draft(CHALLENGE, SOLUTION));
                            var args = JSON.createObjectNode().put("command", "lean lean/Solution.lean");
                            assertEquals("exit=0", work.tools().call("trial", "run_shell", args).strip());
                            assertEquals(SOLUTION, work.draft().solution());
                        }
                        counts.add(ledger.count());
                    }
                    String proof = observations.size() < 2 ? SOLUTION : SOLUTION.replace("exact Nat.add_zero n", "rfl");
                    return new ResearchPilot.Response(REPLY, List.of(), new ProofSources(CHALLENGE, proof));
                }
                @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                        throws IOException, InterruptedException {
                    if (step == 5) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                    assertEquals(4, step);
                    assertTrue(independent && !search);
                    counts.add(ledger.count());
                    String prompt = message.input();
                    var data = JSON.readTree(prompt.substring(prompt.lastIndexOf('\n') + 1));
                    observations.add(JSON.readTree(data.required("execution").textValue()));
                    return observations.size() == 3 ? ProofVerdictTest.pass(prompt)
                            : ProofVerdictTest.reject(prompt, "coverage", "UNKNOWN", "请重新核对第二项证明。");
                }
            };
            ResearchRun stopped;
            var stages = Map.<Integer, Stage>of(4, new ProofStage(), 5, new ReviewStage());
            try (var pilot = new ResearchPilot(book, GAME, profile, 1, stages, progress -> {
                if (progress.activity().startsWith("本机核验第 ")) counts.add(assertDoesNotThrow(ledger::count));
            })) {
                stopped = awaitReplay(pilot.start(ready, 70, revision, channel).toCompletableFuture(), counts);
            }
            assertEquals(3, observations.size());
            var first = observations.getFirst();
            var edited = observations.getLast();
            assertEquals(first, observations.get(1));
            assertEquals(first.at("/runs/0/inputs/challengeSha256"), edited.at("/runs/0/inputs/challengeSha256"));
            assertNotEquals(first.at("/runs/0/inputs/solutionSha256"), edited.at("/runs/0/inputs/solutionSha256"));
            for (var execution : List.of(first, edited)) {
                assertTrue(execution.at("/runs/0/isolated").asBoolean());
                assertEquals(2, execution.at("/runs/0/targets").size());
                var steps = execution.at("/nativeAudit/commands");
                assertEquals(List.of("leanVersion", "lakeVersion", "solution", "challenge", "audit",
                                "exportChallenge", "exportSolution", "replay", "compare"),
                        steps.valueStream().map(step -> step.required("name").textValue()).toList());
                for (var step : steps) assertEquals(0, step.required("exitCode").asInt(-1));
            }
            var reopened = new Notebook(GAME, profile, collection);
            var saved = reopened.run(id).orElseThrow();
            assertEquals(stopped, saved);
            assertTrue(ProofStage.current(new Stage.Context(reopened, GAME, profile, saved, 1, 70, revision)));
            assertEquals(0, ledger.count());
        } finally {
            System.setProperty("java.io.tmpdir", temp);
            if (root == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, root);
        }
    }
}
