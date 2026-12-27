package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofStageEditionTest {
    private static final Path GAME = Path.of(".");
    private static final String TEXT = "Theorem 1. One equals one.";
    @TempDir Path profile;
    private Notebook book;
    private String id;
    private Stage.Context first;

    @BeforeEach void start() throws IOException {
        book = new Notebook(profile, profile);
        id = book.start(book.topics().add("Identity", "Check an equality.").id(), "leanprover/lean4:v4.10.0").id();
        book.saveDraft(id, "Identity", TEXT);
        book.store().saveEvidence(id, "lean/Challenge.lean",
                "theorem Example.identity : (1 : Nat) = 1 := by sorry\n".getBytes(UTF_8));
        String policy = new RuleLoader(GAME.resolve("math_research_public"))
                .snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        first = new Stage.Context(book, GAME, profile, run, 1, 80, revision);
    }

    private ClaimDesk.Review approve(int edition) throws IOException {
        var form = ClaimDesk.template(book, id, edition, GAME, profile).lines()
                .filter(line -> line.startsWith("#")).collect(Collectors.joining("\n"))
                .replace("全文核定=否", "全文核定=是") + "\nC1｜1｜" + TEXT + "｜无｜｜Proof｜Example.identity\n";
        ClaimDesk.save(book, id, edition, GAME, profile, form);
        return ClaimDesk.reviewed(book, id, edition, profile).orElseThrow();
    }

    @Test void unchangedDeclarationsCannotCarryAnOldApprovalIntoANewRegistration() throws IOException {
        var old = approve(1);
        read(first, old, "first", true);
        var original = book.store().readEvidence(id, CLAIMS).orElseThrow();
        book.saveDraft(id, "Revised identity", TEXT);
        String revision = Stage.revisionOf(book, id);
        var prior = first.run().reject(first.run().pending().id(), "重新派发").recover();
        var run = book.saveRun(id, prior.dispatch(revision, first.run().pending().rulesVersion()));
        var second = new Stage.Context(book, GAME, profile, run, 2, 80, revision);
        assertTrue(ClaimDesk.reviewed(book, id, 2, profile).isEmpty());
        assertThrows(IOException.class, () -> read(second, old, "stale", true));
        assertArrayEquals(original, book.store().readEvidence(id, CLAIMS).orElseThrow());

        var fresh = approve(2);
        assertEquals(old.rows(), fresh.rows());
        assertNotEquals(old.approvalSha256(), fresh.approvalSha256());
        assertThrows(IOException.class, () -> read(second, old, "stale", true));
        read(second, fresh, "second", true);
        var registered = JSON.readValue(book.store().readEvidence(id, CLAIMS).orElseThrow(), KnowledgeIndex.Manuscript.class);
        assertEquals(2, registered.edition());
        assertThrows(IOException.class, () -> read(second, old, "stale", false));
        assertEquals(revision, read(second, fresh, "valid", false).revision());
    }

    @Test void aNewApprovalDoesNotAuthorizeAnAnswerReservedForThePreviousEdition() throws Exception {
        book.saveDraft(id, "Revised identity", TEXT);
        var second = new Stage.Context(book, GAME, profile, first.run(), 2, 80, Stage.revisionOf(book, id));
        approve(2);
        var stage = new ProofStage((_, _) -> fail("old reservation started a replay"));
        var answer = new Stage.Answer(JSON.readTree("{\"claims\":[]}"), "old", false);
        var result = stage.apply(second, answer, null);
        assertTrue(result.receipts().isEmpty());
        assertFalse(result.gaps().isEmpty());
        var recheck = ProofStage.recheck(second);
        assertTrue(recheck.receipts().isEmpty());
        assertFalse(recheck.gaps().isEmpty());
        assertTrue(book.store().readEvidence(id, CLAIMS).isEmpty());
    }
}
