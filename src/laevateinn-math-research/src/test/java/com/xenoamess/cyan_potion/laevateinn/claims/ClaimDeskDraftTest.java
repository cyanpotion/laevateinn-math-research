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

class ClaimDeskDraftTest {
    private static final String CANDIDATE = "research/proofs/candidates/v1.json";
    private static final String SOLUTION = "lean/Solution.lean";
    private static final String CHALLENGE = "lean/Challenge.lean";
    private static final String FIRST = "Theorem 1. One equals one.";
    private static final String SECOND = "Theorem 1. Two equals two.";
    private static final Path GAME = Path.of(".");
    @TempDir Path home;
    private Path profile;
    private Notebook notebook;
    private String id;

    @BeforeEach void start() throws IOException {
        profile = home.resolve("player");
        notebook = new Notebook(home, profile);
        id = notebook.start(notebook.topics().add("Identities", "Two equalities.").id(), "stable").id();
        notebook.saveDraft(id, "Identities", FIRST);
        assertTrue(propose(1, "rfl"));
        save(1, confirm(form(1)));
        assertTrue(ClaimDesk.reviewed(notebook, id, 1, profile).isPresent());
    }

    private boolean propose(int edition, String proof) throws IOException {
        String target = edition == 1 ? "Example.one" : "Example.two";
        var row = new ClaimDesk.Row("C1", List.of(1), edition == 1 ? FIRST : SECOND, "无", "Proof", target);
        var data = new JsonMapper().createArrayNode();
        data.addObject().put("target", target).put("statement", ": (" + edition + " : Nat) = " + edition)
                .put("proof", proof);
        return ClaimDesk.proposeProof(notebook, id, edition, profile, List.of(row),
                ProofDraft.assemble(List.of(target), data));
    }

    private String form(int edition) throws IOException {
        return ClaimDesk.template(notebook, id, edition, GAME, profile);
    }

    private String confirm(String form) {
        assertTrue(form.contains("# 启用候选=否 "), form);
        return form.replace("# 启用候选=否 ", "# 启用候选=是 ").replace("# 全文核定=否 ", "# 全文核定=是 ");
    }

    private void save(int edition, String form) throws IOException {
        ClaimDesk.save(notebook, id, edition, GAME, profile, form);
    }

    private byte[] file(String name) throws IOException {
        return notebook.store().readCommittedEvidence(id, name, 2 << 20).orElseThrow();
    }

    private String reviewed(int edition) throws IOException {
        return ClaimDesk.reviewed(notebook, id, edition, profile).orElseThrow().approvalSha256();
    }

    @Test void retryAfterRevocationDoesNotInheritApprovalEvenWithIdenticalChallenge() throws IOException {
        var oldApproval = reviewed(1);
        var oldSolution = file(SOLUTION);
        var oldChallenge = file(CHALLENGE);
        var oldCandidate = file(CANDIDATE);
        assertFalse(propose(1, "decide"));
        assertArrayEquals(oldCandidate, file(CANDIDATE));
        save(1, form(1));
        String staleApproval = form(1).replace("# 全文核定=否 ", "# 全文核定=是 ");
        assertTrue(propose(1, "decide"));
        assertTrue(new String(file(CANDIDATE), UTF_8).contains("decide"));
        assertArrayEquals(oldSolution, file(SOLUTION));
        String preview = form(1);
        assertTrue(preview.contains("Git 历史"));
        assertThrows(IOException.class, () -> save(1, staleApproval));
        assertThrows(IOException.class, () -> save(1, preview.replace("# 全文核定=否 ", "# 全文核定=是 ")));
        assertThrows(IOException.class, () -> save(1, confirm(preview).replace("decide", "rfl")));
        assertThrows(IOException.class, () -> propose(1, "simp"));
        assertTrue(ClaimDesk.reviewed(notebook, id, 1, profile).isEmpty());
        save(1, confirm(preview));
        assertNotEquals(oldApproval, reviewed(1));
        assertArrayEquals(oldChallenge, file(CHALLENGE));
        assertTrue(new String(file(SOLUTION), UTF_8).contains("decide"));
        assertThrows(IOException.class, () -> save(1, confirm(preview)));
        assertFalse(form(1).contains("# 启用候选="));
        try (var files = Files.list(profile.resolve("proof-activations"))) {
            var markers = files.filter(p -> p.toString().endsWith(".txt")).toList();
            assertEquals(1, markers.size());
            assertTrue(Files.size(markers.getFirst()) < 1024);
        }
    }

    @Test void revisedPaperKeepsTheOldGitCandidateAndNeedsNewConsent() throws IOException {
        var old = reviewed(1);
        var oldCandidate = file(CANDIDATE);
        var oldSolution = file(SOLUTION);
        var oldChallenge = file(CHALLENGE);
        notebook.saveDraft(id, "Identities", SECOND);
        assertFalse(form(2).contains("# 全文核定=否 "));
        assertTrue(propose(2, "rfl"));
        var preview = form(2);
        assertTrue(preview.contains("Example.two"), preview);
        assertArrayEquals(oldSolution, file(SOLUTION));
        assertArrayEquals(oldChallenge, file(CHALLENGE));
        save(2, confirm(preview).replace("# 全文核定=是 ", "# 全文核定=否 "));
        assertTrue(ClaimDesk.reviewed(notebook, id, 2, profile).isEmpty());
        assertTrue(new String(file(SOLUTION), UTF_8).contains("Example.two"));
        assertTrue(new String(file(CHALLENGE), UTF_8).contains("Example.two"));
        assertArrayEquals(oldCandidate, file(CANDIDATE));
        save(2, form(2).replace("# 全文核定=否 ", "# 全文核定=是 "));
        assertNotEquals(old, reviewed(2));
    }

    @Test void otherProfileAndLaterManualEditsCannotAuthorizeReplacement() throws IOException {
        var old = file(CHALLENGE);
        Path other = home.resolve("elsewhere");
        var legacy = ClaimDesk.template(notebook, id, 1, GAME, other);
        assertTrue(legacy.contains("缺少本机启用记录"));
        assertFalse(legacy.contains("# 启用候选="));
        notebook.saveDraft(id, "Identities", SECOND);
        assertTrue(propose(2, "rfl"));
        var preview = confirm(form(2));
        String foreign = ClaimDesk.template(notebook, id, 2, GAME, other);
        assertTrue(foreign.contains("缺少本机启用记录"));
        assertFalse(foreign.contains("# 启用候选="));
        assertThrows(IOException.class, () -> ClaimDesk.save(notebook, id, 2, GAME, other, preview));
        String key = id + "\n2\n" + digest(notebook.store().readVersion(id, 2));
        var opened = ClaimDeskDraft.read(notebook, profile, id, 2, key, 1).orElseThrow();
        byte[] manual = "-- hand edited\n".getBytes(UTF_8);
        notebook.store().saveEvidence(id, SOLUTION, manual);
        assertThrows(IOException.class, () -> opened.install(notebook, id, 2, ""));
        assertThrows(IOException.class, () -> save(2, preview));
        assertArrayEquals(old, file(CHALLENGE));
        assertArrayEquals(manual, file(SOLUTION));
        assertFalse(form(2).contains("# 启用候选="));
        assertFalse(form(2).contains("# 全文核定=否 "));
    }

    @Test void damagedActivationCannotBeTreatedAsPermissionToWrite() throws IOException {
        var old = file(SOLUTION);
        save(1, form(1));
        assertTrue(propose(1, "decide"));
        String preview = confirm(form(1));
        try (var files = Files.list(profile.resolve("proof-activations"))) {
            var marker = files.filter(p -> p.toString().endsWith(".txt")).findFirst().orElseThrow();
            Files.writeString(marker, "damaged");
            assertThrows(IOException.class, () -> save(1, preview));
            assertEquals("damaged", Files.readString(marker));
        }
        assertFalse(form(1).contains("# 启用候选="));
        assertFalse(form(1).contains("# 全文核定=否 "));
        assertArrayEquals(old, file(SOLUTION));
    }

    @Test void interruptedInstallRequiresNewConsentAndAnExactOrderedPrefix() throws IOException {
        var oldChallenge = file(CHALLENGE);
        var oldSolution = file(SOLUTION);
        notebook.saveDraft(id, "Identities", SECOND);
        assertTrue(propose(2, "rfl"));
        String stale = confirm(form(2));
        String key = id + "\n2\n" + digest(notebook.store().readVersion(id, 2));
        var draft = ClaimDeskDraft.read(notebook, profile, id, 2, key, 1).orElseThrow();
        // Stop after the Git writes and before the player record and final activation marker.
        draft.install(notebook, id, 2, "");
        byte[] updatedSolution = file(SOLUTION);
        assertTrue(ClaimDesk.reviewed(notebook, id, 2, profile).isEmpty());
        assertThrows(IOException.class, () -> save(2, stale));
        assertTrue(form(2).contains("上次启用未完成"));
        notebook.store().saveEvidence(id, SOLUTION, oldSolution); // Challenge cannot precede Solution.
        assertFalse(form(2).contains("# 启用候选="));
        notebook.store().saveEvidence(id, CHALLENGE, oldChallenge);
        notebook.store().saveEvidence(id, SOLUTION, updatedSolution); // Only Challenge remains.
        var resume = confirm(form(2));
        assertThrows(IOException.class, () -> save(2, stale));
        save(2, resume);
        assertTrue(new String(file(CHALLENGE), UTF_8).contains("Example.two"));
        assertArrayEquals(updatedSolution, file(SOLUTION));
        assertTrue(ClaimDesk.reviewed(notebook, id, 2, profile).isPresent());
    }
}
