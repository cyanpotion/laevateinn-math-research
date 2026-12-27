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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ClaimDeskApprovalTest {
    private static final Path GAME = Path.of(".");
    private static final String STATEMENT = "Theorem 1. One equals one.";
    private static final String TARGET = "Example.identity";
    private static final String HEADER = "theorem Example.identity : (1 : Nat) = 1 := by sorry\n";
    private static final String PAPER = STATEMENT + " Two equals two.\nProof. Both are reflexive.";
    @TempDir Path profile;
    private Notebook book;
    private String id;

    @BeforeEach void approveFirstEdition() throws IOException {
        book = new Notebook(profile, profile);
        id = book.start(book.topics().add("Identities", "Two equalities.").id(), "stable").id();
        book.saveDraft(id, "Identities", PAPER);
        book.store().saveEvidence(id, "lean/Challenge.lean", HEADER.getBytes(UTF_8));
        var item = new ClaimDesk.Row("C1", List.of(1), STATEMENT, "无", "Proof", TARGET);
        ClaimDesk.propose(book, id, 1, profile, List.of(item));
        ClaimDesk.save(book, id, 1, GAME, profile, approval());
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isPresent());
    }

    private String approval() throws IOException {
        return ClaimDesk.template(book, id, 1, GAME, profile).replace("# 全文核定=否", "# 全文核定=是");
    }

    @Test void externalWorkingCopyEditCannotApproveAnOlderArchiveOrLeaveTheDeskGreen() throws IOException {
        String stale = approval();
        Path tex = book.store().open(id).directory().resolve("manuscript/main.tex");
        String saved = Files.readString(tex);
        Files.writeString(tex, saved + "\nTheorem. One equals two.\n");
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        assertThrows(IOException.class, this::approval);
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 1, GAME, profile, stale));
        var report = ClaimDesk.report(book, id, 1, GAME, profile);
        assertTrue(report.contains("工作稿"), report);
        assertFalse(report.contains("本版人工核定与当前独立声明一致"));
        assertEquals(saved, book.store().readVersion(id, 1));
    }

    @Test void anOldReportRemainsReadableButCannotDescribeCurrentApprovalAfterRevision() throws IOException {
        String stale = approval();
        book.saveDraft(id, "Revised identities", PAPER + "\nClaim. Three equals three.");
        assertTrue(ClaimDesk.reviewed(book, id, 2, profile).isEmpty());
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 2, GAME, profile, stale));
        var old = ClaimDesk.report(book, id, 1, GAME, profile);
        assertTrue(old.contains("历史核定"), old);
        assertFalse(old.contains("本版人工核定与当前独立声明一致"));
        var fresh = ClaimDesk.template(book, id, 2, GAME, profile);
        assertTrue(fresh.contains("全文核定=否"));
        assertFalse(fresh.contains("全文核定=是"));
        assertTrue(fresh.contains("未沿用"), fresh);
        assertTrue(ClaimDesk.report(book, id, 2, GAME, profile).contains("重新核定"));
        var second = new ClaimDesk.Row("C2", List.of(3), "Claim. Three equals three.", "无", "Proof", "Example.three");
        var declarations = new JsonMapper().createArrayNode();
        declarations.addObject().put("target", second.target()).put("statement", ": (3 : Nat) = 3").put("proof", "rfl");
        assertFalse(ClaimDesk.proposeProof(book, id, 2, profile, List.of(second),
                ProofDraft.assemble(List.of(second.target()), declarations)));
        var conflict = ClaimDesk.template(book, id, 2, GAME, profile);
        assertTrue(conflict.contains("本版候选未启用"));
        assertTrue(conflict.contains("旧稿声明"));
        assertFalse(conflict.contains("# 启用候选="));
        assertArrayEquals(HEADER.getBytes(UTF_8), book.store().readEvidence(id, "lean/Challenge.lean").orElseThrow());
        assertTrue(ClaimDesk.reviewed(book, id, 2, profile).isEmpty());
    }

    @Test void anotherCandidateOnTheSameLineVoidsTheApprovalShownToThePlayer() throws IOException {
        var second = new ClaimDesk.Row("C2", List.of(1), "Two equals two.", "无", "Proof", "Example.two");
        ClaimDesk.propose(book, id, 1, profile, List.of(second));
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        var report = ClaimDesk.report(book, id, 1, GAME, profile);
        assertFalse(report.contains("本版人工核定与当前独立声明一致"), report);
        assertTrue(report.contains("补项"), report);
        assertFalse(report.contains(second.statement()));
    }

    @Test void reapprovingAnIdenticalListDoesNotReinstateTheRevokedReplayPin() throws IOException {
        var json = new JsonMapper();
        var original = ClaimDesk.reviewed(book, id, 1, profile).orElseThrow();
        var saved = ClaimDesk.template(book, id, 1, GAME, profile);
        ClaimDesk.save(book, id, 1, GAME, profile, saved);
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        ClaimDesk.save(book, id, 1, GAME, profile, approval());
        var current = ClaimDesk.reviewed(book, id, 1, profile).orElseThrow();
        assertEquals(original.rows(), current.rows());
        assertEquals(original.challengeSha256(), current.challengeSha256());
        assertNotEquals(json.writeValueAsString(original), json.writeValueAsString(current));
        assertEquals(current, ClaimDesk.reviewed(new Notebook(profile, profile), id, 1, profile).orElseThrow());
    }

    @Test void anUnchangedLegacyApprovalKeepsItsOriginalSerializedReviewUntilSavedAgain() throws IOException {
        var json = new JsonMapper();
        var store = new ClaimStore(profile);
        String saved = store.read(id, 1);
        String legacy = saved.substring(65).replaceFirst("^approval-v2:", "");
        String key = id + "\n1\n" + ClaimStore.digest(book.store().readVersion(id, 1));
        store.write(id, 1, saved, ClaimStore.digest(key + "\n" + legacy) + "\n" + legacy);
        var old = ClaimDesk.reviewed(book, id, 1, profile).orElseThrow();
        var serialized = json.readTree(json.writeValueAsBytes(old));
        assertEquals(3, serialized.size());
        assertEquals(ClaimStore.digest(HEADER), serialized.get("challengeSha256").textValue());
        assertTrue(serialized.has("rows") && serialized.has("excluded"));
        ClaimDesk.save(book, id, 1, GAME, profile, approval());
        var fresh = ClaimDesk.reviewed(book, id, 1, profile).orElseThrow();
        assertEquals(old.rows(), fresh.rows());
        assertTrue(fresh.approvalSha256().matches("[0-9a-f]{64}"));
    }
}
