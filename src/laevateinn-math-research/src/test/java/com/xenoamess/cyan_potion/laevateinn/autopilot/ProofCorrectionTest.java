package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class ProofCorrectionTest {
    private static final Path GAME = Path.of(".");
    private static final String BAD = "rw [h, List.count_append]\nsimp";
    private static final String FIX = "simp [h]";
    @TempDir Path profile;
    private Notebook book;
    private Stage.Context c;
    private String rules;

    private Notebook reopen() throws IOException {
        return new Notebook(GAME, profile, profile.resolve("collection"));
    }

    @BeforeEach void setup() throws IOException {
        book = reopen();
        String id = book.start(book.topics().add("Paths", "Count marks.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Paths", "First.\nMarked.\nLast.");
        var rows = List.of(
                new ClaimDesk.Row("V1C1", List.of(1), "First.", "无", "正文第 1 行", "Path.first"),
                new ClaimDesk.Row("V1C2", List.of(2), "Marked.", "无", "正文第 2 行", "Path.noMark"),
                new ClaimDesk.Row("V1C3", List.of(3), "Last.", "无", "正文第 3 行", "Path.last"));
        ClaimDesk.propose(book, id, 1, profile, rows);
        rules = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var first = ResearchRun.start(id, 4).dispatch(revision, rules);
        var report = new StepReport(revision, "证明未完成。", StepReport.Meaning.INCOMPLETE, "未完成", List.of("缺少证明"), List.of());
        var ready = first.finish(first.pending().id(), report);
        book.saveRun(id, ready);
        c = new Stage.Context(book, GAME, profile, ready, 1, 70, revision);
        assertThrows(ProofCorrection.Unavailable.class, this::open);
        var prefix = JSON.createArrayNode();
        prefix.addObject().put("target", "Path.first").put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        prefix.addObject().put("target", "Path.noMark").put("statement",
                "(w u v : List (Option Bool)) (h : w = List.append u (List.cons Option.none v)) : ¬ List.count Option.none w = 0")
                .put("proof", BAD);
        ProofBatchStore.save(c, rules, rows, prefix);
    }

    private ProofCorrection open() throws IOException {
        return ProofCorrection.open(reopen(), c.id(), 1, GAME, profile);
    }

    @Test void fixesOnlyTheInspectedProofAndResumesWithoutSharingIt() throws Exception {
        var edit = open();
        assertEquals(2, edit.size());
        String form = edit.template(2);
        assertTrue(form.endsWith(BAD));
        assertFalse(edit.toString().contains("noMark"));
        edit.save(2, form.replace(BAD, FIX));
        var current = open();
        assertEquals(edit.template(1), current.template(1));
        assertEquals(form.replace(BAD, FIX), current.template(2));
        assertThrows(IOException.class, () -> edit.save(2, form));
        assertEquals(current.template(2), open().template(2));
        assertEquals(c.run(), reopen().run(c.id()).orElseThrow());
        assertTrue(ClaimDesk.reviewed(book, c.id(), 1, profile).isEmpty());
        assertTrue(book.store().readEvidence(c.id(), "research/proofs/candidates/v1.json").isEmpty());
        var prompt = new ProofStage().context(c);
        assertTrue(prompt.contains("start=3"));
        assertFalse(prompt.contains(FIX) || prompt.contains("Path.noMark") || prompt.contains("Option.none"));
    }

    @Test void refusesChangedHeadersOrUnsafeProofWithoutEchoingTheText() throws Exception {
        var edit = open();
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.template(0));
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.template(3));
        var form = edit.template(2);
        for (var invalid : List.of(edit.template(1), form.replace("¬", ""), form.replace(BAD, "sorry"),
                form.replace(BAD, " "), form.replace(BAD, "secret".repeat(1500)), form.replace(BAD, "exact secret"))) {
            var problem = assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.save(2, invalid));
            assertFalse(problem.getMessage().contains("secret"));
        }
        assertEquals(form, open().template(2));
    }

    @Test void aReservationOrUnsettledResponseFreezesCorrections() throws Exception {
        var edit = open();
        String change = edit.template(2).replace(BAD, FIX);
        var pending = c.run().dispatch(c.revision(), rules);
        for (var run : List.of(pending, pending.uncertain(pending.pending().id()))) {
            book.saveRun(c.id(), run);
            assertThrows(ProofCorrection.Unavailable.class, this::open);
            assertThrows(IOException.class, () -> edit.save(2, change));
        }
    }

    @Test void aNewEditionCannotInheritAnOpenCorrection() throws Exception {
        var edit = open();
        book.saveDraft(c.id(), "Paths", "Changed text.");
        assertThrows(IOException.class, this::open);
        assertThrows(IOException.class, () -> edit.save(2, edit.template(2).replace(BAD, FIX)));
    }
}
