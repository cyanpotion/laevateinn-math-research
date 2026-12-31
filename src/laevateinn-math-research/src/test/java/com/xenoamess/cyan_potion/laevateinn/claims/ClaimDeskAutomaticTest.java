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

import static com.xenoamess.cyan_potion.laevateinn.claims.ClaimStore.digest;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Git and profile behavior only. An installed candidate supplies no proof-verification result. */
final class ClaimDeskAutomaticTest {
    private static final String CANDIDATE = "research/proofs/candidates/v1.json";
    private static final String CHALLENGE = "lean/Challenge.lean";
    private static final String SOLUTION = "lean/Solution.lean";
    private static final String STATEMENT = "Theorem 1. One equals one.";
    private static final String QUESTION = "theorem Auto.one : (1 : Nat) = 1 := by sorry\n";
    private static final String ANSWER = QUESTION.replace("sorry", "rfl");
    private static final List<ClaimDesk.Row> ROWS = List.of(
            new ClaimDesk.Row("C1", List.of(1), STATEMENT, "无", "正文第 2 行", "Auto.one"));
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;

    @BeforeEach void start() throws IOException {
        profile = home.resolve("player");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Identities", "An equality.").id(), "stable").id();
        book.saveDraft(id, "Identities", STATEMENT + "\nProof. Reflexivity.");
    }

    private void stage(int edition, String answer) throws IOException {
        assertTrue(ClaimDesk.proposeProofSources(book, id, edition, profile, ROWS, QUESTION, answer));
    }

    private ClaimDesk.Review activate(int edition) throws IOException {
        return ClaimDesk.activateAutomatic(book, id, edition, profile).orElseThrow();
    }

    private void blocked(int edition) throws IOException {
        assertTrue(ClaimDesk.automatic(book, id, edition, profile).isEmpty());
        assertTrue(ClaimDesk.activateAutomatic(book, id, edition, profile).isEmpty());
    }

    private byte[] committed(String path) throws IOException {
        return book.store().readCommittedEvidence(id, path).orElseThrow();
    }

    private String form() throws IOException {
        return ClaimDesk.template(book, id, 1, home, profile);
    }

    private ClaimDeskDraft draft(int edition) throws IOException {
        String key = id + "\n" + edition + "\n" + digest(book.store().readVersion(id, edition));
        return ClaimDeskDraft.read(book, profile, id, edition, key, 2).orElseThrow();
    }

    @Test void onlyThisProfileCanActivateItsGitProposalAndReadItBackAfterRestart() throws IOException {
        stage(1, ANSWER);
        Path other = home.resolve("other");
        assertTrue(ClaimDesk.automatic(book, id, 1, profile).isEmpty());
        assertTrue(ClaimDesk.activateAutomatic(book, id, 1, other).isEmpty());
        assertTrue(book.store().readEvidence(id, CHALLENGE).isEmpty());
        book = new Notebook(home, profile);
        var review = activate(1);
        assertTrue(ClaimDesk.automatic(review));
        assertEquals("auto:" + digest(new String(committed(CANDIDATE), UTF_8)), review.approvalSha256());
        assertEquals(digest(QUESTION), review.challengeSha256());
        assertEquals(ROWS, review.rows());
        assertEquals(List.of(), review.excluded());
        assertEquals("", review.exceptionsDigest());
        assertArrayEquals(ANSWER.getBytes(UTF_8), committed(SOLUTION));
        book = new Notebook(home, profile);
        assertEquals(review, ClaimDesk.automatic(book, id, 1, profile).orElseThrow());
        assertEquals(review, activate(1));
        assertTrue(ClaimDesk.automatic(book, id, 1, other).isEmpty());
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        assertTrue(new ClaimStore(profile).read(id, 1).isEmpty());
        assertTrue(ClaimDesk.excerpt(book, id, 1, home, profile).isEmpty());
        assertTrue(form().contains("保存标注后将由你接手"));
        String report = ClaimDesk.report(book, id, 1, home, profile);
        assertTrue(report.contains("自动研究已启用本版候选，共 1 项。未记录人工核定。"), report);
        assertFalse(report.contains(STATEMENT));
        assertFalse(report.contains("请在最新研究笔记逐条标注"));
    }

    @Test void movedProofCanBeReadForVerificationButCannotBeInstalledOrReplaced() throws IOException {
        stage(1, ANSWER);
        var review = activate(1);
        Path other = home.resolve("other");
        var original = committed(SOLUTION);
        assertEquals(review, ClaimDesk.archivedProof(book, id, 1, other).orElseThrow());
        assertTrue(ClaimDesk.automatic(book, id, 1, other).isEmpty());
        assertTrue(ClaimDesk.activateAutomatic(book, id, 1, other).isEmpty());
        assertArrayEquals(original, committed(SOLUTION));
        var module = book.store().open(id).directory().resolve(SOLUTION);
        Files.writeString(module, ANSWER + "-- local edit");
        assertTrue(ClaimDesk.archivedProof(book, id, 1, other).isEmpty());
        assertEquals(ANSWER + "-- local edit", Files.readString(module));
    }

    @Test void aCorrectionAndANewEditionEachNeedTheirOwnExactCandidate() throws IOException {
        var declarations = new JsonMapper().createArrayNode();
        declarations.addObject().put("target", "Auto.one").put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        assertTrue(ClaimDesk.proposeProof(book, id, 1, profile, ROWS,
                ProofDraft.assemble(List.of("Auto.one"), declarations)));
        var first = activate(1);
        stage(1, ANSWER);
        assertTrue(ClaimDesk.automatic(book, id, 1, profile).isEmpty());
        var next = activate(1);
        assertNotEquals(first.approvalSha256(), next.approvalSha256());
        String stale = form().replace("# 全文核定=否 ", "# 全文核定=是 ");
        String corrected = ANSWER.replace("rfl", "decide");
        stage(1, corrected);
        var fixed = activate(1);
        assertEquals(next.challengeSha256(), fixed.challengeSha256());
        assertNotEquals(next.approvalSha256(), fixed.approvalSha256());
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 1, home, profile, stale));
        assertArrayEquals(corrected.getBytes(UTF_8), committed(SOLUTION));
        var prior = committed(CANDIDATE);
        book.saveDraft(id, "Revised", STATEMENT + "\nProof. Reflexivity again.");
        blocked(1);
        blocked(2);
        assertTrue(ClaimDesk.earlierAutomaticInputs(book, id, 2, profile));
        book.store().saveEvidence(id, SOLUTION, ANSWER.getBytes(UTF_8));
        assertFalse(ClaimDesk.earlierAutomaticInputs(book, id, 2, profile));
        book.store().saveEvidence(id, SOLUTION, corrected.getBytes(UTF_8));
        stage(2, corrected);
        assertNotEquals(fixed.approvalSha256(), activate(2).approvalSha256());
        assertArrayEquals(prior, committed(CANDIDATE));
        assertTrue(ClaimDesk.reviewed(book, id, 2, profile).isEmpty());
    }

    @Test void aChangedProposalCompanionOrWorkingCopyStopsAutomaticUseWithoutRepairs() throws IOException {
        stage(1, ANSWER);
        var initial = committed(CANDIDATE);
        var changed = new String(initial, UTF_8).replace("rfl", "decide").getBytes(UTF_8);
        book.store().saveEvidence(id, CANDIDATE, changed);
        blocked(1);
        assertTrue(book.store().readEvidence(id, SOLUTION).isEmpty());
        book.store().saveEvidence(id, CANDIDATE, initial);
        var review = activate(1);
        book.store().saveEvidence(id, CANDIDATE, changed);
        blocked(1);
        book.store().saveEvidence(id, CANDIDATE, initial);
        for (String file : List.of(CHALLENGE, SOLUTION, "lean/comparator.json", "lean/lake-manifest.json")) {
            byte[] original = committed(file);
            byte[] manual = "-- manual edit\n".getBytes(UTF_8);
            book.store().saveEvidence(id, file, manual);
            blocked(1);
            assertArrayEquals(manual, committed(file));
            book.store().saveEvidence(id, file, original);
        }
        assertEquals(review, activate(1));
        Path source = book.store().open(id).directory().resolve("manuscript/main.tex");
        Files.writeString(source, Files.readString(source) + "\nA handwritten change.\n");
        blocked(1);
    }

    @Test void interruptedAutomaticInstallResumesButAnInterruptedPlayerInstallDoesNot() throws IOException {
        stage(1, ANSWER);
        assertTrue(draft(1).installAutomatic(book, id, 1));
        book = new Notebook(home, profile);
        assertTrue(ClaimDesk.automatic(book, id, 1, profile).isEmpty());
        var first = activate(1);
        assertTrue(ClaimDesk.automatic(first));
        stage(1, ANSWER.replace("rfl", "decide"));
        draft(1).install(book, id, 1, "");
        book = new Notebook(home, profile);
        blocked(1);
        assertTrue(form().contains("上次启用未完成"));
        assertTrue(new ClaimStore(profile).read(id, 1).isEmpty());
    }

    @Test void resumingDoesNotStartANewInstallOrReplaceAnEditedFile() throws IOException {
        stage(1, ANSWER);
        assertTrue(ClaimDesk.resumeAutomatic(book, id, 1, profile));
        assertTrue(book.store().readEvidence(id, SOLUTION).isEmpty());
        assertTrue(draft(1).installAutomatic(book, id, 1));
        Path edited = book.store().open(id).directory().resolve(SOLUTION);
        String text = ANSWER + "-- player edit\n";
        Files.writeString(edited, text);
        assertFalse(ClaimDesk.resumeAutomatic(book, id, 1, profile));
        assertEquals(text, Files.readString(edited));
        assertTrue(ClaimDesk.automatic(book, id, 1, profile).isEmpty());
    }

    @Test void manuallyEnabledInputsStayUnderPlayerControlAcrossRevisions() throws IOException {
        stage(1, ANSWER);
        ClaimDesk.save(book, id, 1, home, profile, form().replace("# 启用候选=否 ", "# 启用候选=是 "));
        blocked(1);
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        book.saveDraft(id, "Revised", STATEMENT + "\nProof. Reflexivity again.");
        stage(2, ANSWER.replace("rfl", "decide"));
        blocked(2);
        assertArrayEquals(ANSWER.getBytes(UTF_8), committed(SOLUTION));
    }

    @Test void manualApprovalAndRevocationSupersedeTheAutomaticPath() throws IOException {
        stage(1, ANSWER);
        activate(1);
        ClaimDesk.save(book, id, 1, home, profile, form().replace("# 全文核定=否 ", "# 全文核定=是 "));
        var manual = ClaimDesk.reviewed(book, id, 1, profile).orElseThrow();
        assertFalse(ClaimDesk.automatic(manual));
        blocked(1);
        assertEquals(manual, ClaimDesk.reviewed(book, id, 1, profile).orElseThrow());
        ClaimDesk.save(book, id, 1, home, profile, form());
        var saved = new ClaimStore(profile).read(id, 1);
        blocked(1);
        stage(1, ANSWER.replace("rfl", "decide"));
        blocked(1);
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        assertArrayEquals(ANSWER.getBytes(UTF_8), committed(SOLUTION));
        assertEquals(saved, new ClaimStore(profile).read(id, 1));
    }

    @Test void matchingManualFileCannotBeClaimedByFillingTheOtherGaps() throws IOException {
        stage(1, ANSWER);
        book.store().saveEvidence(id, CHALLENGE, QUESTION.getBytes(UTF_8));
        blocked(1);
        assertTrue(book.store().readEvidence(id, SOLUTION).isEmpty());
        assertArrayEquals(QUESTION.getBytes(UTF_8), committed(CHALLENGE));
    }
}
