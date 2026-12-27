package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.*;
import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofStageTest {
    @TempDir Path home;
    private static final Path GAME = Path.of(".");
    private static final String LOCK = "leanprover/lean4:v4.10.0";
    private static final String HEADER = "theorem Example.identity : (1 : Nat) = 1";
    private static final String CHALLENGE = HEADER + " := by sorry\n";
    private static final String SOLUTION = HEADER + " := by rfl\n";
    private static final String CONFIG = """
            {"challenge_module":"Challenge","solution_module":"Solution",
             "theorem_names":["Example.identity"],"permitted_axioms":[]}
            """;
    private static final String MANIFEST = "{\"version\":\"1.2.0\",\"packages\":[]}";
    private static final String BODY = "Theorem 1. One equals one.";
    private static final String PROPOSAL = """
            {"claims":[{"line":1,"statement":"Theorem 1. One equals one.","target":"Example.identity"}]}
            """;
    private static final String WITH_DRAFT = """
            {"claims":[{"line":1,"statement":"Theorem 1. One equals one.","target":"Example.identity",
                        "premises":"无","evidenceLine":1}],
             "declarations":[{"target":"Example.identity","statement":": (1 : Nat) = 1","proof":"rfl"}]}
            """;
    private static final String CANDIDATE = "research/proofs/candidates/v1.json";
    private static final List<String> INPUT_FILES = List.of("lean/Solution.lean", "lean/Challenge.lean",
            "lean/lake-manifest.json", "lean/comparator.json");

    private Stage.Context start() throws Exception {
        return start(BODY);
    }

    private Stage.Context start(String body) throws Exception {
        var book = new Notebook(home, home);
        String id = book.start(book.topics().add("Identity", "Check an equality.").id(), LOCK).id();
        book.saveDraft(id, "Identity", body);
        String policy = new RuleLoader(GAME.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 4).dispatch(revision, policy);
        book.saveRun(id, run);
        return new Stage.Context(book, GAME, home, run, 1, 80, revision);
    }

    private String form(Stage.Context c) throws IOException {
        return ClaimDesk.template(c.notebook(), c.id(), 1, GAME, home);
    }

    private static Stage.Answer proposal(String data) throws IOException {
        return new Stage.Answer(JSON.readTree(data), "test", false);
    }

    private void save(Stage.Context c, String path, String text) throws IOException {
        c.notebook().store().saveEvidence(c.id(), path, text.getBytes(UTF_8));
    }

    private void approve(Stage.Context c) throws IOException {
        save(c, "lean/Challenge.lean", CHALLENGE);
        var template = form(c);
        String form = template.lines().filter(line -> line.startsWith("#")).collect(Collectors.joining("\n"))
                .replace("全文核定=否", "全文核定=是") + "\nC1｜1｜" + BODY + "｜无｜｜private-place｜Example.identity\n";
        assertTrue(ClaimDesk.save(c.notebook(), c.id(), 1, GAME, home, form).contains("已记录本版人工核定"));
    }

    private static ProofStage noTools() {
        return new ProofStage((_, _) -> { throw new AssertionError("unexpected replay"); });
    }

    private String enable(Stage.Context c) throws IOException {
        return form(c).replace("启用候选=否", "启用候选=是");
    }

    private String submit(Stage.Context c, String form) throws IOException {
        return ClaimDesk.save(c.notebook(), c.id(), 1, GAME, home, form);
    }

    @Test void onePlayerSaveCanEnableAndApproveTheExactPreviewButDoesNotVerifyIt() throws Exception {
        var c = start();
        var stage = noTools();
        assertTrue(stage.format(c, false).contains("declarations"));
        var evidence = stage.apply(c, proposal(WITH_DRAFT), null);
        assertTrue(evidence.requiresPlayer(), evidence.gaps().toString());
        assertTrue(evidence.receipts().isEmpty());
        assertTrue(evidence.gaps().stream().anyMatch(g -> g.contains("启用候选")));
        var store = c.notebook().store();
        assertTrue(new String(store.readEvidence(c.id(), CANDIDATE).orElseThrow(), UTF_8).contains("rfl"));
        assertFalse(stage.context(c).contains("rfl"));
        var original = form(c);
        assertTrue(original.contains("# 启用候选=否 "));
        assertTrue(original.contains("# 全文核定=否 "));
        assertTrue(original.contains("｜无｜｜正文第 1 行｜Example.identity"));
        assertTrue(original.contains(HEADER));
        assertTrue(original.contains("rfl"));
        var confirmed = enable(c).replace("全文核定=否", "全文核定=是");
        assertThrows(IOException.class, () -> submit(c, original.replace("全文核定=否", "全文核定=是")));
        assertThrows(IOException.class, () -> submit(c, confirmed.replace("rfl", "trivial")));
        assertThrows(IOException.class, () -> submit(c, confirmed.replace("｜Example.identity", "｜Example.another")));
        assertThrows(IOException.class, () -> submit(c, confirmed.replace("｜无｜", "｜｜")));
        for (var file : INPUT_FILES) {
            assertTrue(original.contains(file));
            assertTrue(store.readEvidence(c.id(), file).isEmpty());
        }
        var result = submit(c, confirmed);
        assertTrue(result.contains("已启用本版 Lean 候选"));
        assertTrue(result.contains("已记录本版人工核定"));
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isPresent());
        assertFalse(form(c).contains("# 启用候选="));
        assertFalse(stage.format(c, false).contains("declarations"));
        for (var file : INPUT_FILES) assertTrue(store.readEvidence(c.id(), file).isPresent());
        assertTrue(store.readEvidence(c.id(), CLAIMS).isEmpty());
        assertFalse(ProofStage.current(c));
        assertThrows(IOException.class, () -> submit(c, confirmed));
        var reviewed = ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).orElseThrow();
        assertEquals("Example.identity", read(c, reviewed, "preview-check", true).claims().getFirst().target());
        assertFalse(ProofStage.current(c));
    }

    @Test void enablingCanBeSeparatedFromApprovalAndEditingThePreviewCannotReplaceExistingFiles() throws Exception {
        var c = start();
        var stage = noTools();
        assertTrue(stage.apply(c, proposal(WITH_DRAFT), null).requiresPlayer());
        assertTrue(submit(c, enable(c)).contains("尚未重放"));
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isEmpty());
        assertTrue(stage.apply(c, proposal(WITH_DRAFT), null).requiresPlayer());
        assertTrue(c.notebook().store().readEvidence(c.id(), CLAIMS).isEmpty());
        submit(c, form(c).replace("全文核定=否", "全文核定=是"));
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isPresent());
        var candidate = c.notebook().store().readEvidence(c.id(), CANDIDATE).orElseThrow();
        assertTrue(stage.apply(c, proposal(WITH_DRAFT.replace("rfl", "decide")), null).receipts().isEmpty());
        assertArrayEquals(candidate, c.notebook().store().readEvidence(c.id(), CANDIDATE).orElseThrow());
    }

    @Test void laterManualFilesAndChangedCandidatesInvalidateThePreviewBeforeAnyInstall() throws Exception {
        var c = start();
        var stage = noTools();
        var store = c.notebook().store();
        stage.apply(c, proposal(WITH_DRAFT), null);
        String first = enable(c);
        String altered = new String(store.readEvidence(c.id(), CANDIDATE).orElseThrow(), UTF_8).replace("rfl", "decide");
        save(c, CANDIDATE, altered);
        assertThrows(IOException.class, () -> submit(c, first));
        assertTrue(stage.apply(c, proposal(WITH_DRAFT), null).requiresPlayer());
        assertEquals(altered, new String(store.readEvidence(c.id(), CANDIDATE).orElseThrow(), UTF_8));
        String pending = enable(c);
        save(c, "lean/Solution.lean", "manual");
        assertThrows(IOException.class, () -> submit(c, pending));
        assertFalse(form(c).contains("# 启用候选="));
        assertTrue(form(c).contains("已保留原件"));
        assertEquals("manual", new String(store.readEvidence(c.id(), "lean/Solution.lean").orElseThrow(), UTF_8));
        for (var file : INPUT_FILES.subList(1, INPUT_FILES.size())) assertTrue(store.readEvidence(c.id(), file).isEmpty());
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isEmpty());
    }

    @Test void invalidDraftsAndClaimsStayOutOfGitAndCanBeRetried() throws Exception {
        var c = start();
        var stage = noTools();
        for (String proposal : List.of(WITH_DRAFT.replace("rfl", "sorry"),
                WITH_DRAFT.replace("rfl", "rfl\\n#eval 1"), WITH_DRAFT.replace("evidenceLine\":1", "evidenceLine\":2"),
                WITH_DRAFT.replace("无", "无\\n# 全文核定=是"), WITH_DRAFT.replaceFirst("Example.identity", "Example.other"),
                WITH_DRAFT.replace("\"proof\":", "\"file\":\"lean/T.lean\",\"proof\":"))) {
            var result = stage.apply(c, proposal(proposal), null);
            assertFalse(result.requiresPlayer());
            assertFalse(result.gaps().isEmpty());
            assertTrue(result.receipts().isEmpty());
        }
        for (var file : INPUT_FILES) assertTrue(c.notebook().store().readEvidence(c.id(), file).isEmpty());
        assertTrue(c.notebook().store().readEvidence(c.id(), CANDIDATE).isEmpty());
        assertFalse(form(c).contains("启用候选"));
    }

    @Test void proposalsRemainUntrustedAndCannotConfirmOrReplaceThePlayersList() throws Exception {
        var c = start();
        var stage = new ProofStage((_, _) -> { throw new AssertionError("unexpected tools"); });
        var result = stage.apply(c, proposal(PROPOSAL), null);
        assertTrue(result.receipts().isEmpty());
        assertTrue(result.requiresPlayer());
        assertTrue(result.gaps().stream().anyMatch(g -> g.contains("全文核定")));
        assertTrue(form(c).contains("待审候选"));
        assertTrue(form(c).contains("Example.identity"));
        assertTrue(c.notebook().store().readEvidence(c.id(), CLAIMS).isEmpty());
        assertFalse(ProofStage.current(c));
        for (String invalid : List.of(PROPOSAL.replace("One equals one.", "Unrelated."),
                PROPOSAL.replace("Example.identity", "not a declaration"),
                "{\"claims\":[],\"passed\":true,\"receipt\":\"LOCAL_PROOFS\"}")) {
            var rejected = stage.apply(c, proposal(invalid), null);
            assertFalse(rejected.gaps().isEmpty());
            assertTrue(rejected.receipts().isEmpty());
        }
        var pending = form(c);
        approve(c);
        assertThrows(IOException.class, () -> ClaimDesk.save(c.notebook(), c.id(), 1, GAME, home, pending));
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isPresent());
        assertFalse(stage.context(c).contains("private-place"));
        String earlier = form(c).replace("全文核定=否", "全文核定=是");
        save(c, "lean/Challenge.lean", CHALLENGE + "-- changed\n");
        assertThrows(IOException.class, () -> ClaimDesk.save(c.notebook(), c.id(), 1, GAME, home, earlier));
        assertTrue(stage.apply(c, proposal(PROPOSAL), null).receipts().isEmpty());
        assertTrue(form(c).contains("private-place"));
        assertFalse(form(c).contains("待审候选"));
    }

    @Test void theActualVerifierDoesNotPromoteAnInventoryWithoutToolsOrProofInputs() throws Exception {
        var c = start();
        approve(c);
        var evidence = ProofStage.recheck(c);
        assertTrue(evidence.requiresPlayer());
        assertEquals(List.of(StepReport.Check.INVENTORY), evidence.receipts().stream().map(StepReport.Receipt::check).toList(),
                evidence.gaps().toString());
        assertTrue(evidence.gaps().stream().anyMatch(g -> g.contains("官方核验未执行")));
        assertFalse(ProofStage.current(c));
        assertEquals(c.run(), c.notebook().run(c.id()).orElseThrow());
        assertFalse(new String(c.notebook().store().readEvidence(c.id(), CLAIMS).orElseThrow(), UTF_8)
                .contains("private-place"));
    }

    @Test void unaccountedHeadingsRequireHumanReviewAndARegularEditRevokesIt() throws Exception {
        var c = start(BODY + "\nTheorem 2. Heading repeated in the contents.");
        assertThrows(IOException.class, () -> approve(c));
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isEmpty());
        String confirmed = form(c).lines().filter(line -> line.startsWith("#")).collect(Collectors.joining("\n"))
                .replace("全文核定=否", "全文核定=是").replace("已核对误报行=", "已核对误报行=2")
                + "\nC1｜1｜" + BODY + "｜无｜｜Proof 1｜Example.identity\n";
        ClaimDesk.save(c.notebook(), c.id(), 1, GAME, home, confirmed);
        assertEquals(List.of(2), ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).orElseThrow().excluded());
        ClaimDesk.save(c.notebook(), c.id(), 1, GAME, home, form(c));
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isEmpty());
    }


    @Test void successfulSyntheticReplayMustRemainBoundToTheSameBytesAndRevision() throws Exception {
        var c = start();
        approve(c);
        save(c, "lean/Solution.lean", SOLUTION);
        save(c, "lean/lake-manifest.json", MANIFEST);
        save(c, "lean/comparator.json", CONFIG);
        var stage = new ProofStage(ProofStageTest::synthetic);
        var evidence = stage.apply(c, proposal("{\"claims\":[]}"), null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertEquals(Set.of(StepReport.Check.INVENTORY, StepReport.Check.LOCAL_PROOFS), evidence.receipts()
                .stream().map(StepReport.Receipt::check).collect(Collectors.toSet()));
        var report = new StepReport(c.revision(), "本机检查通过。官方核验未执行。", StepReport.Meaning.COMPLETE,
                "本机检查通过", evidence.gaps(), evidence.receipts());
        assertEquals(5, c.run().finish(c.run().pending().id(), report).step());
        assertTrue(ProofStage.current(c));
        assertTrue(stage.context(c).contains("本机 Comparator"));
        assertFalse(stage.context(c).contains("private-place"));
        save(c, "lean/Solution.lean", CHALLENGE);
        assertFalse(ProofStage.current(c));
        save(c, "lean/Solution.lean", SOLUTION);
        assertTrue(ProofStage.current(c));
        c.notebook().saveDraft(c.id(), "Updated", BODY + " More.");
        assertFalse(ProofStage.current(c));
        assertThrows(IOException.class, () -> stage.apply(c, proposal(PROPOSAL), null));
    }

    @Test void thePlayersSeparateRegistrationIsNeverOverwritten() throws Exception {
        var c = start();
        approve(c);
        save(c, CLAIMS, "{\"manual\":true}");
        var stage = new ProofStage((_, _) -> { throw new AssertionError("untrusted inventory"); });
        assertTrue(stage.apply(c, proposal(PROPOSAL), null).receipts().isEmpty());
        assertEquals("{\"manual\":true}", new String(c.notebook().store().readEvidence(c.id(), CLAIMS)
                .orElseThrow(), UTF_8));
    }

    // Synthetic kernel and Comparator observations. No executable or model is contacted.
    private static LocalProofVerifier.Outcome synthetic(Path root, Inventory inventory) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(inventory);
        String statement = hash(HEADER.getBytes(UTF_8));
        assertEquals(statement, inventory.claims().getFirst().statementSha256());
        var target = new Target("C1", "Example.identity", statement, true, true, true, true, false, List.of(), List.of());
        var runs = List.of(Tool.LEAN, Tool.COMPARATOR).stream().map(tool -> {
            boolean lean = tool == Tool.LEAN;
            var inputs = new Inputs(LOCK, hash(MANIFEST.getBytes(UTF_8)), "Challenge", hash(CHALLENGE.getBytes(UTF_8)),
                    "Solution", hash(SOLUTION.getBytes(UTF_8)), lean ? "" : hash(CONFIG.getBytes(UTF_8)));
            return new Run(tool, inputs, lean ? "4.10.0" : "synthetic", "5.0", "Linux", "Linux", true,
                    true, true, lean ? List.of("lean", "Solution.lean") : List.of("comparator", "--json"),
                    "synthetic", 0, false, List.of(target));
        }).toList();
        byte[] replay = JSON.writeValueAsBytes(new Replay(inventory.revision(), inventory.session(), hash(bytes), runs));
        return new LocalProofVerifier.Outcome(Formalization.verify(root, inventory.revision(), inventory.session(), bytes, replay),
                bytes, replay);
    }
}
