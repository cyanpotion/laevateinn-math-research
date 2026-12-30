package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.career.Evidence;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.lesson.Lesson;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Simulated verifier observations only. The test never executes proof tools or manuscript code. */
final class PublicProofReplayTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BODY = "Theorem A. Every natural number equals itself.";
    private static final String SESSION = "simulated-verifier";
    @TempDir Path home;

    @Test void aNewEditionWithIdenticalTextCannotInheritProofCreditAtShelving() throws Exception {
        Path profile = home.resolve("profile");
        var desk = new Notebook(home, profile);
        String card = desk.topics().add("Equality", "Does reflexivity hold?").id();
        String id = desk.start(card, "4.23.0", 10).id();
        Paper first = desk.saveDraft(id, 0, "Equality", BODY);
        String initial = LessonBook.revision(desk.store(), id);
        var evidence = freeze(first, initial);
        var verified = evidence.verify();
        assertTrue(verified.passed(), verified::report);
        assertTrue(verified.summary().contains("官方核验未执行"));

        var run = skipUntil(desk.run(id).orElseThrow(), 4, initial).dispatch(initial, "rules");
        String conclusion = "本版全文所有数学结论均已完成形式化证明。";
        run = run.finish(run.pending().id(), new StepReport(initial, conclusion + "官方核验未执行。",
                StepReport.Meaning.COMPLETE, conclusion, verified.gaps(), verified.receipts()));
        assertEquals(5, run.step());
        desk.saveRun(id, run);
        var firstSummary = new Career(profile).refresh(desk);
        assertEquals(Set.of(id), firstSummary.localProofs());
        var unlocked = firstSummary.unlockedAt().get(Career.Achievement.LOCAL_PROOFS);
        assertNotNull(unlocked);

        // The text hash is unchanged. Only the edition pin reveals that the replay is stale.
        Paper second = desk.saveDraft(id, 1, "Equality", BODY);
        String current = LessonBook.revision(desk.store(), id);
        assertNotEquals(initial, current);
        assertEquals(desk.store().readVersion(id, 1), desk.store().readVersion(id, 2));
        Files.write(evidence.root.resolve("paper.json"), Files.readAllBytes(second.directory().resolve("paper.json")));
        assertFalse(evidence.verify().inventoryVerified());

        run = skipUntil(run, 7, current).dispatch(current, "rules");
        var receipts = new LessonBook(home).save(desk.store(), run,
                new Lesson("文字一致", "稿次变化", "定理一", "全篇同文重存", "先核对版号"));
        run = run.pause().finish(run.pending().id(), new StepReport(current, "经验已归档。",
                StepReport.Meaning.COMPLETE, "经验已归档", List.of(), receipts));
        assertEquals(ResearchRun.Status.PAUSED, run.status());
        desk.saveRun(id, run);
        assertEquals(0, new Career(profile).refresh(desk).completed());
        var reopened = new Notebook(home, profile);
        reopened.saveRun(id, reopened.run(id).orElseThrow().resume());
        assertEquals(Notebook.Kind.COMPLETED, reopened.kind(id));
        var career = new Career(profile);
        var shelf = career.refresh(reopened);
        assertEquals(1, shelf.completed());
        assertEquals(2, shelf.completions().getFirst().edition());
        assertEquals(Set.of(1, 2, 3, 5, 6), shelf.completions().getFirst().skipped());
        assertTrue(shelf.localProofs().isEmpty());
        assertEquals(unlocked, shelf.unlockedAt().get(Career.Achievement.LOCAL_PROOFS));

        // Relabelling an old result with the current revision cannot replace a fresh local check.
        var relabelled = new Evidence(List.of(), Map.of(id, new Evidence.Replay(current, verified)));
        assertTrue(career.refresh(reopened, relabelled).localProofs().isEmpty());
        var rechecked = freeze(second, current).verify();
        assertTrue(rechecked.passed(), rechecked::report);
        var fresh = new Evidence(List.of(), Map.of(id, new Evidence.Replay(current, rechecked)));
        var updated = career.refresh(reopened, fresh);
        assertEquals(Set.of(id), updated.localProofs());
        assertEquals(unlocked, updated.unlockedAt().get(Career.Achievement.LOCAL_PROOFS));
        assertEquals(1.0, updated.affection());
        assertEquals(shelf.completions(), updated.completions());
    }

    private static ResearchRun skipUntil(ResearchRun run, int target, String revision) {
        for (int step = run.step(); step < target; step++) {
            for (int i = 0; i < run.limit(); i++) {
                run = run.dispatch(revision, "rules");
                run = run.finish(run.pending().id(), StepReport.unverified(revision, "缺少证据。"));
            }
            run = LegacySkip.skip(run);
            assertEquals(step + 1, run.step());
        }
        return run;
    }

    private record Frozen(Path root, String revision, byte[] inventory, byte[] replay) {
        Result verify() {
            return Formalization.verify(root, revision, SESSION, inventory, replay);
        }
    }

    private Frozen freeze(Paper paper, String revision) throws Exception {
        int edition = paper.versions().size();
        Path root = Files.createDirectory(home.resolve("snapshot-" + edition));
        var source = Files.readAllBytes(paper.versions().getLast().source());
        var main = write(root, "manuscript/main.tex", source);
        write(root, "editions/v%03d/main.tex".formatted(edition), source);
        write(root, "paper.json", Files.readAllBytes(paper.directory().resolve("paper.json")));
        String lock = Files.readString(paper.directory().resolve("lean/lean-toolchain")).strip();
        write(root, "lean/lean-toolchain", (lock + "\n").getBytes(UTF_8));
        String statement = digest("(n : Nat) : n = n".getBytes(UTF_8));
        var claims = List.of(new Claim("A", "Result.self", statement, true));
        var registered = write(root, "research/claims.json", JSON.writeValueAsBytes(Map.of(
                "paperId", paper.id(), "edition", edition, "sourceSha256", main, "claims", claims)));
        byte[] inventory = JSON.writeValueAsBytes(new Inventory(revision, SESSION, registered,
                Map.of("main.tex", main), true, List.of(), claims));
        String manifest = write(root, "lean/lake-manifest.json", "{\"version\":\"1.2.0\",\"packages\":[]}".getBytes(UTF_8));
        String declaration = "theorem Result.self (n : Nat) : n = n := by ";
        String challenge = write(root, "lean/Challenge.lean", (declaration + "sorry").getBytes(UTF_8));
        String solution = write(root, "lean/Solution.lean", (declaration + "rfl").getBytes(UTF_8));
        String config = write(root, "lean/comparator.json", JSON.writeValueAsBytes(Map.of(
                "challenge_module", "Challenge", "solution_module", "Solution",
                "theorem_names", List.of("Result.self"), "permitted_axioms", List.of())));
        var targets = List.of(new Target("A", "Result.self", statement,
                true, true, true, true, false, List.of(), List.of()));
        var lean = new Run(Tool.LEAN, new Inputs(lock, manifest, "Challenge", challenge, "Solution", solution, ""),
                "4.23.0", "simulated", "Windows", "Windows", true, true, true,
                List.of("lean", "Solution.lean"), "Synthetic Lean result", 0, false, targets);
        var local = new Run(Tool.COMPARATOR, new Inputs(lock, manifest, "Challenge", challenge, "Solution", solution, config),
                "simulated", "simulated", "Windows", "Linux", true, true, true,
                List.of("lake", "comparator"), "Synthetic Comparator result", 0, false, targets);
        byte[] replay = JSON.writeValueAsBytes(new Replay(revision, SESSION, digest(inventory), List.of(lean, local)));
        return new Frozen(root, revision, inventory, replay);
    }

    private static String write(Path root, String filename, byte[] content) throws Exception {
        Path file = root.resolve(filename);
        Files.createDirectories(file.getParent());
        Files.write(file, content);
        return digest(content);
    }

    private static String digest(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
