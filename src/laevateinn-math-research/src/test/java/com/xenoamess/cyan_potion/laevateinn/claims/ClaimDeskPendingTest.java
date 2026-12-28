package com.xenoamess.cyan_potion.laevateinn.claims;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ClaimDeskPendingTest {
    private static final String BODY = "Lemma 1. One equals one.\nTheorem 2. Two equals two.\nProof. By reflexivity.";
    private static final List<ClaimDesk.Row> ROWS = List.of(
            new ClaimDesk.Row("Base_9", List.of(1), "One equals one.", "无", "正文第 3 行", "Example.one"),
            new ClaimDesk.Row("C2", List.of(2), "Two equals two.", "n ≥ 1；n = 2", "Proof of Theorem 2",
                    "Example.two", List.of("Base_9")));
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;

    @BeforeEach void start() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Identities", "Two equalities.").id(), "stable").id();
        book.saveDraft(id, "Identities", BODY);
        ClaimDesk.propose(book, id, 1, profile, ROWS);
    }

    @Test void reopeningPreservesEveryFieldInOrderWithoutSharingFormText() throws IOException {
        var reopened = new Notebook(home, profile);
        var rows = ClaimDesk.pendingCandidates(reopened, id, 1, profile);
        assertEquals(ROWS, rows);
        assertThrows(UnsupportedOperationException.class, rows::clear);
        assertEquals(rows.size(), ClaimDesk.pendingCount(reopened, id, 1, profile));
        var locations = ClaimDesk.pendingLocations(reopened, id, 1, profile);
        assertTrue(locations.contains("→L3"));
        assertFalse(locations.contains("Base_9"));
        assertFalse(locations.contains("n ≥ 1"));
        assertFalse(locations.contains("Proof of Theorem 2"));
    }

    @Test void revisionDoesNotInheritCandidatesEvenWhenBothExcerptsStillMatch() throws IOException {
        book.saveDraft(id, "Identities", BODY + "\nA new paragraph.");
        assertTrue(ClaimDesk.pendingCandidates(book, id, 2, profile).isEmpty());
        assertThrows(IOException.class, () -> ClaimDesk.pendingCandidates(book, id, 1, profile));
        var next = List.of(ROWS.getFirst());
        ClaimDesk.propose(book, id, 2, profile, next);
        assertEquals(next, ClaimDesk.pendingCandidates(book, id, 2, profile));
    }

    @Test void approvedRowsAreNoLongerPending() throws IOException {
        String challenge = "theorem Example.one : (1 : Nat) = 1 := by sorry\n"
                + "theorem Example.two : (2 : Nat) = 2 := by sorry\n";
        book.store().saveEvidence(id, "lean/Challenge.lean", challenge.getBytes(UTF_8));
        var form = ClaimDesk.template(book, id, 1, home, profile).replace("# 全文核定=否", "# 全文核定=是");
        ClaimDesk.save(book, id, 1, home, profile, form);
        assertEquals(ROWS, ClaimDesk.reviewed(book, id, 1, profile).orElseThrow().rows());
        assertTrue(ClaimDesk.pendingCandidates(book, id, 1, profile).isEmpty());
    }

    @Test void anUnapprovedProofDraftAlsoExcludesEarlierCandidates() throws IOException {
        var declarations = new JsonMapper().createArrayNode();
        declarations.addObject().put("target", "Example.one").put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        declarations.addObject().put("target", "Example.two").put("statement", ": (2 : Nat) = 2").put("proof", "rfl");
        var draft = ProofDraft.assemble(ROWS.stream().map(ClaimDesk.Row::target).toList(), declarations);
        assertTrue(ClaimDesk.proposeProof(book, id, 1, profile, ROWS, draft));
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        assertTrue(ClaimDesk.pendingCandidates(book, id, 1, profile).isEmpty());
    }
}
