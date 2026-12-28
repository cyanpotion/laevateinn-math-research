package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.CLAIMS;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ApprovedDependencyIndexTest {
    private static final Path GAME = Path.of(".");
    private static final int EDITION = 2;
    private static final String LEMMA = "Lemma 1. Every natural number equals itself.";
    private static final String THEOREM = "Theorem 2. One equals one.";
    @TempDir Path root;

    private Notebook open() throws IOException {
        return new Notebook(GAME, root.resolve("profile"), root.resolve("researches"));
    }

    private KnowledgeIndex registerAndRebuild(String id) throws IOException {
        var book = open();
        var profile = root.resolve("profile");
        var review = ClaimDesk.reviewed(book, id, EDITION, profile).orElseThrow();
        assertEquals(List.of("B", "A"), review.rows().stream().map(ClaimDesk.Row::id).toList());
        assertTrue(review.rows().getFirst().evidence().contains("PrivateProofLocation"));
        var context = new Stage.Context(book, GAME, profile, book.run(id).orElseThrow(), EDITION, 70,
                Stage.revisionOf(book, id));
        ProofStageInventory.read(context, review, "registration", true);

        var reopened = open();
        byte[] saved = reopened.store().readEvidence(id, CLAIMS).orElseThrow();
        assertFalse(new String(saved, UTF_8).contains("PrivateProofLocation"));
        var index = KnowledgeIndex.rebuild(reopened.store(), reopened.rules(), Set.of(id));
        assertTrue(index.unavailable().isEmpty(), index.unavailable()::toString);
        return index;
    }

    @Test void forwardDependencyFollowsTheApprovedEditionAndDisappearsAfterReapproval() throws IOException {
        var profile = root.resolve("profile");
        var book = open();
        String id = book.start(book.topics().add("Identity", "Check an instance.").id(), "stable").id();
        book.saveDraft(id, "Identity", LEMMA);
        book.saveDraft(id, "Identity", LEMMA + "\n" + THEOREM + "\nProof. By reflexivity.");
        var declarations = JSON.createArrayNode();
        declarations.addObject().put("target", "Example.identity")
                .put("statement", "(n : Nat) : n = n").put("proof", "rfl");
        declarations.addObject().put("target", "Example.one")
                .put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        var draft = ProofDraft.assemble(List.of("Example.identity", "Example.one"), declarations);
        for (var file : draft.files().entrySet()) book.store().saveEvidence(id, file.getKey(), file.getValue());
        var policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        book.saveRun(id, ResearchRun.start(id, 4).dispatch(Stage.revisionOf(book, id), policy));
        var form = ClaimDesk.template(book, id, EDITION, GAME, profile).lines()
                .filter(line -> line.startsWith("#")).collect(Collectors.joining("\n"))
                .replace("# 全文核定=否", "# 全文核定=是") + "\n"
                + "B｜2｜" + THEOREM + "｜无｜A｜F:/PrivateProofLocation/theorem｜Example.one\n"
                + "A｜1｜" + LEMMA + "｜无｜｜F:/PrivateProofLocation/lemma｜Example.identity\n";
        ClaimDesk.save(book, id, EDITION, GAME, profile, form);

        var index = registerAndRebuild(id);
        var a = new KnowledgeIndex.Key(id, "A");
        var b = new KnowledgeIndex.Key(id, "B");
        var lemma = index.find(a).orElseThrow();
        assertEquals(EDITION, lemma.pin().edition());
        assertEquals(LEMMA, lemma.claim().statement());
        assertEquals(THEOREM, index.find(b).orElseThrow().claim().statement());
        assertEquals(KnowledgeIndex.Status.UNCHECKED, lemma.claim().status());
        assertEquals(1, index.uses(b).size());
        var link = index.uses(b).getFirst();
        assertEquals(b, link.consumer());
        assertEquals(lemma.pin(), link.use().source());
        assertEquals(List.of(link), index.users(a));
        assertEquals(KnowledgeIndex.Purpose.RESULT, link.use().purpose());
        assertEquals(KnowledgeIndex.Reason.NOT_PROVED, index.review().get(link));

        var editor = open();
        String revised = ClaimDesk.template(editor, id, EDITION, GAME, profile).replace("｜无｜A｜", "｜无｜｜");
        ClaimDesk.save(editor, id, EDITION, GAME, profile, revised);
        assertTrue(ClaimDesk.reviewed(editor, id, EDITION, profile).isEmpty());
        String approved = ClaimDesk.template(editor, id, EDITION, GAME, profile).replace("# 全文核定=否", "# 全文核定=是");
        ClaimDesk.save(editor, id, EDITION, GAME, profile, approved);
        var updated = registerAndRebuild(id);
        assertEquals(lemma, updated.find(a).orElseThrow());
        assertEquals(THEOREM, updated.find(b).orElseThrow().claim().statement());
        assertTrue(updated.uses(b).isEmpty());
        assertTrue(updated.users(a).isEmpty());
        assertTrue(updated.review().isEmpty());
    }
}
