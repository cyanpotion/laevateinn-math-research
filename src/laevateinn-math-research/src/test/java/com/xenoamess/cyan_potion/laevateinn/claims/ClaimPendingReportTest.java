package com.xenoamess.cyan_potion.laevateinn.claims;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ClaimPendingReportTest {
    private static final String PENDING = "自动研究待审";
    private static final String BROKEN = "无法读取待审候选";
    private static final ClaimDesk.Row FIRST = new ClaimDesk.Row("C1", List.of(1, 3),
            "One equals one.", "Private first premise", "Private first proof", "Pending.one");
    private static final ClaimDesk.Row SECOND = new ClaimDesk.Row("C2", List.of(2),
            "Two equals two.", "Private second premise", "Private second proof", "Pending.two");
    private static final List<ClaimDesk.Row> ROWS = List.of(FIRST, SECOND);
    private static final String BODY = "Lemma 1. One equals one.\nTwo equals two.\nOne equals one.";
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;

    @BeforeEach void setUp() throws IOException {
        profile = home.resolve("player");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Identities", "Two equalities.").id(), "stable").id();
        book.saveDraft(id, "Identities", BODY);
    }

    private static void assertPrivate(String text) {
        for (var row : ROWS) {
            assertFalse(text.contains(row.statement()));
            assertFalse(text.contains(row.premises()));
            assertFalse(text.contains(row.evidence()));
            assertFalse(text.contains(row.target()));
        }
    }

    private String report(int edition) throws IOException {
        var text = ClaimDesk.report(book, id, edition, home, profile);
        assertPrivate(text);
        return text;
    }

    private void assertPending(int count) throws IOException {
        var text = report(1);
        assertTrue(text.contains("候选 1 行"));
        assertTrue(text.contains(PENDING + " " + count + " 项"));
        assertEquals(text.indexOf(PENDING), text.lastIndexOf(PENDING));
        assertTrue(ClaimDesk.excerpt(book, id, 1, home, profile).isEmpty());
    }

    private void proposeProof() throws IOException {
        var declarations = new JsonMapper().createArrayNode();
        for (int i = 1; i <= ROWS.size(); i++) {
            declarations.addObject().put("target", ROWS.get(i - 1).target())
                    .put("statement", ": (" + i + " : Nat) = " + i).put("proof", "rfl");
        }
        var draft = ProofDraft.assemble(ROWS.stream().map(ClaimDesk.Row::target).toList(), declarations);
        assertTrue(ClaimDesk.proposeProof(book, id, 1, profile, ROWS, draft));
    }

    private void saveAndCheck() throws IOException {
        var form = ClaimDesk.template(book, id, 1, home, profile);
        assertTrue(form.contains(SECOND.target()));
        var saved = ClaimDesk.save(book, id, 1, home, profile, form);
        assertFalse(saved.contains(PENDING));
        assertFalse(report(1).contains(PENDING));
        var excerpt = ClaimDesk.excerpt(book, id, 1, home, profile);
        assertFalse(excerpt.isEmpty());
        assertFalse(excerpt.contains(PENDING));
        assertPrivate(excerpt);
    }

    @Test void twoProposalsSpanningThreeLinesCountSeparatelyFromTheOneHeading() throws IOException {
        assertFalse(report(1).contains(PENDING));
        ClaimDesk.propose(book, id, 1, profile, ROWS);
        assertPending(2);
        saveAndCheck();
    }

    @Test void proofPreviewTakesPrecedenceOverThePlainProposalAndDoesNotGrantApproval() throws IOException {
        ClaimDesk.propose(book, id, 1, profile, List.of(FIRST));
        assertPending(1);
        proposeProof();
        assertPending(2);
        saveAndCheck();
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
    }

    @Test void anotherEditionCannotInheritEitherPendingList() throws IOException {
        ClaimDesk.propose(book, id, 1, profile, List.of(FIRST));
        proposeProof();
        assertPending(2);
        book.saveDraft(id, "Identities", BODY + "\nA new paragraph.");
        var latest = report(2);
        assertFalse(latest.contains(PENDING));
        assertFalse(latest.contains(BROKEN));
        assertTrue(ClaimDesk.excerpt(book, id, 2, home, profile).isEmpty());
    }

    @Test void unreadableProposalIsReportedWithoutEchoingItOrInventingACount() throws IOException {
        ClaimDesk.propose(book, id, 1, profile, ROWS);
        try (var files = Files.list(profile.resolve("claim-candidates"))) {
            var candidate = files.filter(p -> p.toString().endsWith(".txt")).findFirst().orElseThrow();
            Files.writeString(candidate, "BROKEN_PRIVATE_ROW");
        }
        var text = report(1);
        assertTrue(text.contains(BROKEN));
        assertFalse(text.contains("BROKEN_PRIVATE_ROW"));
        assertFalse(text.contains(PENDING));
        assertTrue(ClaimDesk.excerpt(book, id, 1, home, profile).isEmpty());
    }
}
