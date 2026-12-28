package com.xenoamess.cyan_potion.laevateinn.claims;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

/** These tests stage text and exercise the player's Git-backed review only. They never run Lean. */
class ClaimDeskSourcesTest {
    private static final String CANDIDATE = "research/proofs/candidates/v1.json";
    private static final String CHALLENGE = "lean/Challenge.lean";
    private static final String SOLUTION = "lean/Solution.lean";
    private static final String CONFIG = "lean/comparator.json";
    private static final String MANIFEST = "lean/lake-manifest.json";
    private static final String QUESTION = """
            theorem Pair.zeroRight
                (m n : Nat) :
                m + 0 = m ∧ n + 0 = n := by sorry
            theorem Pair.one : (1 : Nat) = 1 := by sorry
            """;
    private static final String ANSWER = """
            private theorem keep (n : Nat) : n + 0 = n := by
              rfl

            theorem Pair.zeroRight
                (m n : Nat) :
                m + 0 = m ∧ n + 0 = n := by
              induction m with
              | zero =>
                induction n with
                | zero => exact ⟨rfl, rfl⟩
                | succ k ih => exact ⟨keep 0, keep (k + 1)⟩
              | succ j ih => exact ⟨keep (j + 1), keep n⟩
            theorem Pair.one : (1 : Nat) = 1 := by
              exact keep 1
            """;
    private static final List<ClaimDesk.Row> ROWS = List.of(
            new ClaimDesk.Row("C1", List.of(1), "Theorem 1. Adding zero preserves each coordinate.",
                    "无", "Proof 1", "Pair.zeroRight"),
            new ClaimDesk.Row("C2", List.of(2), "Theorem 2. One equals one.",
                    "无", "Proof 2", "Pair.one"));
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;

    @BeforeEach void start() throws IOException {
        profile = home.resolve("player");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Pairs", "Two identities.").id(), "stable").id();
        book.saveDraft(id, "Pairs", ROWS.getFirst().statement() + "\n" + ROWS.getLast().statement());
    }

    private boolean propose(String challenge, String solution) throws IOException {
        return ClaimDesk.proposeProofSources(book, id, 1, profile, ROWS, challenge, solution);
    }

    private String preview() throws IOException {
        return ClaimDesk.template(book, id, 1, Path.of("."), profile);
    }

    private void save(String form) throws IOException {
        ClaimDesk.save(book, id, 1, Path.of("."), profile, form);
    }

    private byte[] committed(String path) throws IOException {
        return book.store().readCommittedEvidence(id, path, 2 << 20).orElseThrow();
    }

    private static String enable(String form) {
        assertTrue(form.contains("# 启用候选=否 "));
        return form.replace("# 启用候选=否 ", "# 启用候选=是 ");
    }

    private static ProofDraft restricted() throws IOException {
        var data = JSON.createArrayNode();
        data.addObject().put("target", "Pair.zeroRight").put("statement", "(m n : Nat) : m + 0 = m ∧ n + 0 = n")
                .put("proof", "constructor\nrfl\nrfl");
        data.addObject().put("target", "Pair.one").put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        return ProofDraft.assemble(ROWS.stream().map(ClaimDesk.Row::target).toList(), data);
    }

    @Test void fullModulesSurviveRestartAndRequireAnUnchangedExplicitPreview() throws IOException {
        String question = QUESTION.replace("\n", "\r\n");
        String solution = "/-\n# 启用候选=是 fake\n# 全文核定=是 fake\n-/\n"
                + "-- a line\n".repeat(10_001) + "-- " + "x".repeat(9000) + "\n" + ANSWER.stripTrailing();
        assertTrue(propose(question, solution));
        var saved = JSON.readTree(committed(CANDIDATE));
        assertEquals(question, saved.path("challenge").textValue());
        assertEquals(solution, saved.path("solution").textValue());
        assertFalse(saved.has("declarations"));
        book = new Notebook(home, profile);
        String form = preview();
        assertTrue(form.contains("# │ # 启用候选=是 fake\n# │ # 全文核定=是 fake\n"));
        assertTrue(form.contains("# │ private theorem keep"));
        assertTrue(form.contains("# │     induction n with"));
        assertTrue(form.contains("# │   exact keep 1\n"));
        assertThrows(IOException.class, () -> save(enable(form).replace("exact keep 1", "sorry")));
        save(form);
        for (String path : List.of(CHALLENGE, SOLUTION, CONFIG, MANIFEST))
            assertTrue(book.store().readEvidence(id, path).isEmpty());
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        save(enable(preview()));
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        assertArrayEquals(question.getBytes(UTF_8), committed(CHALLENGE));
        assertArrayEquals(solution.getBytes(UTF_8), committed(SOLUTION));
        var trusted = restricted().files();
        assertArrayEquals(trusted.get(CONFIG), committed(CONFIG));
        assertArrayEquals(trusted.get(MANIFEST), committed(MANIFEST));
        assertFalse(preview().contains("# 启用候选=否 "));
    }

    @Test void formatsCanReplaceOnlyAnAlreadyActivatedAndUnapprovedProposal() throws IOException {
        var draft = restricted();
        assertTrue(ClaimDesk.proposeProof(book, id, 1, profile, ROWS, draft));
        assertThrows(IOException.class, () -> propose(QUESTION, ANSWER));
        save(enable(preview()));
        assertTrue(propose(QUESTION, ANSWER));
        assertArrayEquals(draft.files().get(SOLUTION), committed(SOLUTION));
        assertThrows(IOException.class, () -> ClaimDesk.proposeProof(book, id, 1, profile, ROWS, draft));
        save(enable(preview()));
        assertTrue(ClaimDesk.proposeProof(book, id, 1, profile, ROWS, draft));
        assertArrayEquals(ANSWER.getBytes(UTF_8), committed(SOLUTION));
        save(enable(preview()));
        assertArrayEquals(draft.files().get(SOLUTION), committed(SOLUTION));
    }

    @Test void changedGitCandidateInvalidatesTheOpenFormAndCannotSupplyAPathOrConfig() throws IOException {
        assertTrue(propose(QUESTION, ANSWER));
        String stale = enable(preview());
        var candidate = JSON.readValue(committed(CANDIDATE), ObjectNode.class);
        candidate.put("solution", ANSWER + "-- revised\n");
        book.store().saveEvidence(id, CANDIDATE, JSON.writeValueAsBytes(candidate));
        assertThrows(IOException.class, () -> save(stale));
        assertTrue(preview().contains("# │ -- revised"));
        candidate.put("path", "../other.lean");
        candidate.put("comparator", "{}");
        book.store().saveEvidence(id, CANDIDATE, JSON.writeValueAsBytes(candidate));
        assertFalse(preview().contains("# 启用候选=否 "));
        assertTrue(book.store().readEvidence(id, CHALLENGE).isEmpty());
        assertTrue(book.store().readEvidence(id, SOLUTION).isEmpty());
    }

    @Test void replacingAnyInstalledCompanionInvalidatesSourceApprovalAndPreventsOverwrite() throws IOException {
        assertTrue(propose(QUESTION, ANSWER));
        save(enable(preview()).replace("# 全文核定=否 ", "# 全文核定=是 "));
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isPresent());
        assertFalse(propose(QUESTION, ANSWER + "\n"));
        for (String file : List.of(SOLUTION, CONFIG, MANIFEST)) {
            byte[] original = committed(file);
            byte[] edited = "manual\n".getBytes(UTF_8);
            book.store().saveEvidence(id, file, edited);
            assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
            assertThrows(IOException.class, () -> propose(QUESTION, ANSWER + "\n"));
            assertArrayEquals(edited, committed(file));
            book.store().saveEvidence(id, file, original);
        }
    }

    @Test void rejectsUnsafeOrUnpreviewableTextBeforeWritingTheCandidate() throws IOException {
        String before = preview();
        for (String bad : List.of("", " \n", "\0", "\t", "\rX", "\u2028", "\u202e", "\ud800", "\ufeff")) {
            assertThrows(IOException.class, () -> propose(bad, ANSWER));
            assertThrows(IOException.class, () -> propose(QUESTION, bad));
        }
        assertThrows(IOException.class, () -> propose("漢".repeat(350_000) + "\0", ANSWER));
        assertThrows(IOException.class, () -> propose(QUESTION, ANSWER + "\n".repeat(900_000) + "\t"));
        assertTrue(book.store().readEvidence(id, CANDIDATE).isEmpty());
        assertEquals(before, preview());
    }
}
