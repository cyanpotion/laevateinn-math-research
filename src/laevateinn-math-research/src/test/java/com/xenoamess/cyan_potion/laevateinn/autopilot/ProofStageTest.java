package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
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
    private static final String COMPLETE = "本版全文所有数学结论均已完成形式化证明。";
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

    @Test void longClaimFieldsStillRequireAnExactSingleLineExcerpt() throws Exception {
        String statement = "A".repeat(10_000) + " equals itself.";
        String premises = "Given ".repeat(2_000) + "a natural number.";
        var context = start(statement);
        var claims = JSON.createArrayNode();
        var claim = claims.addObject().put("line", 1).put("statement", statement)
                .put("premises", premises).put("target", "Trial.large").put("evidenceLine", 1);
        var row = ProofStage.candidates(context, claims).getFirst();
        assertEquals(statement, row.statement());
        assertEquals(premises, row.premises());
        claim.put("statement", statement + "x");
        assertNull(ProofStage.candidates(context, claims));
        claim.put("statement", statement).put("premises", premises + "\nextra");
        assertNull(ProofStage.candidates(context, claims));
    }

    @Test void onePlayerSaveCanEnableAndApproveTheExactPreviewButDoesNotVerifyIt() throws Exception {
        var c = start();
        var stage = noTools();
        String request = stage.format(c, false);
        assertTrue(request.contains("declarations"));
        assertTrue(request.contains("每个独立断言单列一项"));
        assertTrue(request.contains("不要只摘引导语"));
        assertTrue(request.contains("逐项检查前提能否同时成立"));
        assertTrue(request.contains("勿将待证的最短性、唯一性或其他结论列作前提"));
        assertTrue(request.contains("本项直接论证的起点"));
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
        assertFalse(result.requiresPlayer());
        assertTrue(result.gaps().stream().anyMatch(g -> g.contains("premises") && g.contains("declarations")));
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
        var report = new StepReport(c.revision(), COMPLETE, StepReport.Meaning.COMPLETE,
                COMPLETE, evidence.gaps(), evidence.receipts());
        assertEquals(5, c.run().finish(c.run().pending().id(), report).step());
        assertTrue(ProofStage.current(c));
        assertTrue(ProofStage.currentSummary(c).orElseThrow().contains("已隔离"));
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

    @Test void onlyIdenticalResubmissionWithCurrentLocalReceiptsCanSkipTheTrial() throws Exception {
        var c = start();
        approve(c);
        save(c, "lean/Solution.lean", SOLUTION);
        save(c, "lean/lake-manifest.json", MANIFEST);
        save(c, "lean/comparator.json", CONFIG);
        var stage = new ProofStage(ProofStageTest::synthetic);
        var prior = stage.apply(c, proposal("{\"claims\":[]}"), null).receipts();
        assertEquals(2, prior.size());
        var files = new ProofSources(CHALLENGE, SOLUTION, PROPOSAL);
        var inputs = ProofStage.TrialInputs.of(submission(files, PROPOSAL));
        var next = submission(files, PROPOSAL);
        assertTrue(inputs.canSkipTrial(c, next, prior));
        assertFalse(inputs.canSkipTrial(c, next, List.of()));
        assertFalse(inputs.canSkipTrial(c, next, prior.reversed()));
        assertFalse(inputs.canSkipTrial(c, proposal(PROPOSAL), prior));
        assertFalse(inputs.canSkipTrial(c, submission(files, PROPOSAL.replace("identity", "changed")), prior));
        for (var changed : List.of(new ProofSources(CHALLENGE + "\n", SOLUTION, PROPOSAL),
                new ProofSources(CHALLENGE, SOLUTION.replace("rfl", "sorry"), PROPOSAL),
                new ProofSources(CHALLENGE, SOLUTION, PROPOSAL + "\n"))) {
            assertFalse(inputs.canSkipTrial(c, submission(changed, PROPOSAL), prior));
        }
        save(c, "lean/Solution.lean", CHALLENGE);
        assertFalse(inputs.canSkipTrial(c, next, prior));
        save(c, "lean/Solution.lean", SOLUTION);
        assertTrue(inputs.canSkipTrial(c, next, prior));
        c.notebook().saveDraft(c.id(), "Updated", BODY + " Another claim.");
        assertFalse(inputs.canSkipTrial(c, next, prior));
    }

    private static Stage.Answer submission(ProofSources sources, String data) throws IOException {
        return new Stage.Answer(JSON.readTree(data), UUID.randomUUID().toString(), false, Instant.now(), Instant.now(),
                false, StepReport.Meaning.COMPLETE, List.of(), sources);
    }

    @Test void replayRetainsEverySafeDiagnosisAndTargetInOrderAcrossReopening() throws Exception {
        var body = new ArrayList<String>();
        var challenge = new StringBuilder();
        var rows = new StringBuilder();
        var diagnostics = new ArrayList<String>();
        for (int n = 1; n <= 10; n++) {
            String target = "Example.identity" + n;
            String statement = "Theorem " + n + ". " + n + " equals itself.";
            body.add(statement);
            challenge.append("theorem ").append(target).append(" : (").append(n).append(" : Nat) = ")
                    .append(n).append(" := by sorry\n");
            rows.append("\nC").append(n).append("｜").append(n).append("｜").append(statement)
                    .append("｜无｜｜Proof ").append(n).append("｜").append(target);
            diagnostics.add("Solution.lean:" + n + ":4: error: unsolved goals");
        }
        var c = start(String.join("\n", body));
        save(c, "lean/Challenge.lean", challenge.toString());
        String template = form(c).lines().filter(line -> line.startsWith("#")).collect(Collectors.joining("\n"));
        submit(c, template.replace("全文核定=否", "全文核定=是") + rows);
        String detail = "Solution.lean:11:2: error: type mismatch\n  " + "Nat → ".repeat(80) + "Bool";
        diagnostics.add(detail);
        String header = "本机诊断 solution exit=1 timeout=false，以下内容仅供排错。\n";
        String compiler = header + "Solution.lean:12:2: error: Type mismatch\n"
                + "  n / 2\nhas type\n  Nat\nbut is expected to have type\n  Bool\n".repeat(9400)
                + "Solution.lean:13:4: error: unsolved goals\n⊢ @List.range_succ n = ys";
        diagnostics.add(compiler);
        var expected = new ArrayList<String>();
        var stage = new ProofStage((root, inventory) -> {
            byte[] bytes = JSON.writeValueAsBytes(inventory);
            byte[] replay = JSON.writeValueAsBytes(new Replay(inventory.revision(), inventory.session(), hash(bytes), List.of()));
            var checked = Formalization.verify(root, inventory.revision(), inventory.session(), bytes, replay);
            assertEquals(20, checked.gaps().size());
            expected.add(checked.summary());
            expected.addAll(diagnostics);
            expected.addAll(checked.gaps());
            var issues = new ArrayList<>(diagnostics);
            issues.add(detail);
            issues.add(checked.gaps().getFirst());
            issues.addAll(List.of("C:\\private", "/home/private", "private@example.org", "请复核清单疑点 · private",
                    "独立清单未核对稿源", "API_KEY=private", header + "Solution.lean:14:1: error: file /opt/local",
                    header + "Audit.lean:1:2: error: user@example.org", header + "Solution.lean:9:2: error: token=test"));
            var result = new Result(checked.inventoryVerified(), checked.known(), checked.lean(), checked.comparator(),
                    checked.both(), issues, checked.receipts(), checked.isolation());
            return new LocalProofVerifier.Outcome(result, bytes, replay);
        });
        var evidence = stage.apply(c, proposal(EMPTY), null);
        assertTrue(evidence.gaps().contains(compiler));
        assertEquals(expected, evidence.gaps());
        var report = new StepReport(c.revision(), COMPLETE, StepReport.Meaning.BLOCKED, COMPLETE,
                evidence.gaps(), evidence.receipts(), evidence.gaps().size());
        c.notebook().saveRun(c.id(), c.run().finish(c.run().pending().id(), report));
        var reopened = new Notebook(home, home).run(c.id()).orElseThrow();
        assertEquals(expected, reopened.history().getLast().report().localGaps());
        var account = UUID.randomUUID().toString();
        for (var harness : Notebook.Harness.values()) {
            var findings = String.join("\n", evidence.gaps());
            StageHistory.append(c.profile(), c.id(), 4, account, harness.name(), UUID.randomUUID().toString(),
                    c.revision(), COMPLETE, findings);
            var history = StageHistory.indexed(c.profile(), c.id(), 4, account, harness.name());
            assertEquals(findings, history.diagnostics());
            assertTrue(history.text().endsWith(findings + "\n\n"));
            assertTrue(history.feedback(history.text(), c.revision()).contains("request.txt offset="));
        }
    }

    @Test void reopeningAfterComparatorFailuresCarriesOnlyTheLastLocalDiagnosis() throws Exception {
        var c = start();
        approve(c);
        save(c, "lean/Solution.lean", SOLUTION);
        save(c, "lean/lake-manifest.json", MANIFEST);
        save(c, "lean/comparator.json", CONFIG);
        String unavailable = "本机 Comparator 未执行。请核对本机 Lake 是否可启动。";
        String invalid = "原生 Comparator 核验未通过，请核对导出内容、目标、公理清单与报告格式。";
        var sessions = new HashSet<String>();
        for (String reason : List.of(unavailable, invalid)) {
            var stage = new ProofStage((root, inventory) -> {
                assertTrue(sessions.add(inventory.session()));
                var full = JSON.readValue(synthetic(root, inventory).replayBytes(), Replay.class);
                // A failed launch can retain a standalone kernel run. An invalid report supplies neither check.
                var runs = reason.equals(unavailable) ? List.of(full.runs().getFirst()) : List.<Run>of();
                var bytes = JSON.writeValueAsBytes(inventory);
                var replay = JSON.writeValueAsBytes(new Replay(full.revision(), full.session(), hash(bytes), runs));
                var checked = Formalization.verify(root, inventory.revision(), inventory.session(), bytes, replay);
                var result = new Result(checked.inventoryVerified(), checked.known(), checked.lean(), checked.comparator(),
                        checked.both(), List.of(reason), checked.receipts(), checked.isolation());
                return new LocalProofVerifier.Outcome(result, bytes, replay);
            });
            var evidence = stage.apply(c, proposal(EMPTY), null);
            assertTrue(evidence.requiresPlayer());
            assertTrue(evidence.gaps().getFirst().contains(reason.equals(unavailable) ? "Lean 1/1" : "Lean 0/1"));
            assertEquals(List.of(StepReport.Check.INVENTORY),
                    evidence.receipts().stream().map(StepReport.Receipt::check).toList());
            String quoted = reason.equals(unavailable) ? invalid : unavailable;
            var gaps = new ArrayList<>(List.of(quoted));
            gaps.addAll(evidence.gaps());
            var report = new StepReport(c.revision(), COMPLETE, StepReport.Meaning.BLOCKED, COMPLETE,
                    gaps, evidence.receipts(), evidence.gaps().size());
            c.notebook().saveRun(c.id(), c.run().finish(c.run().pending().id(), report));
            var reopened = new Notebook(home, home);
            var retry = reopened.run(c.id()).orElseThrow().recover()
                    .dispatch(c.revision(), c.run().pending().rulesVersion());
            c = new Stage.Context(reopened, GAME, home, reopened.saveRun(c.id(), retry), 1, 80, c.revision());
            var context = stage.context(c);
            assertTrue(context.contains(reason));
            assertFalse(context.contains(quoted));
            assertEquals("", ProofStage.nativeFailureAdvice(reason + " private"));
            assertFalse(ProofStage.current(c));
        }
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


    private static final String SECOND = "Theorem 2. Two equals two.";
    private static final String HEADER_TWO = "theorem Example.playerName : (2 : Nat) = 2";
    private static final String BOTH = """
            {"claims":[{"line":1,"statement":"Theorem 1. One equals one.","target":"Example.identity"},
                       {"line":1,"statement":"Theorem 2. Two equals two.","target":"Example.second"}]}
            """;
    private static final String EMPTY = "{\"claims\":[]}";

    private Stage.Context firstOnly(String extra) throws Exception {
        var c = start(BODY + " " + extra);
        approve(c);
        save(c, "lean/Solution.lean", SOLUTION);
        save(c, "lean/lake-manifest.json", MANIFEST);
        save(c, "lean/comparator.json", CONFIG);
        var evidence = new ProofStage(ProofStageTest::synthetic).apply(c, proposal(EMPTY), null);
        assertTrue(evidence.gaps().isEmpty());
        assertTrue(ProofStage.current(c));
        return c;
    }

    @Test void aNullRegistrationStopsVerificationWithoutReplacingTheFile() throws Exception {
        var c = firstOnly("A remark.");
        save(c, CLAIMS, "null");
        assertFalse(ProofStage.current(c));
        var evidence = noTools().apply(c, proposal(EMPTY), null);
        assertTrue(evidence.requiresPlayer());
        assertTrue(evidence.receipts().isEmpty());
        assertEquals("null", new String(c.notebook().store().readEvidence(c.id(), CLAIMS).orElseThrow(), UTF_8));
    }

    private RuleSelection selectPrivateRules(Path library) throws IOException {
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"4":["MEMORY.md"]}}
                """);
        Files.writeString(library.resolve("MEMORY.md"), "Local notes\nCheck the declarations.\nCheck every premise.");
        var choice = new RuleSelection(GAME, home);
        choice.choosePrivate(library);
        choice.approve(choice.preview("MEMORY.md", "2"));
        return choice;
    }

    @Test void reservationsAndReopenedProofsFollowTheSelectedExcerpts(@TempDir Path library) throws Exception {
        var original = firstOnly("A remark.");
        var choice = selectPrivateRules(library);
        assertFalse(ProofStage.current(original));
        assertTrue(noTools().apply(original, proposal(EMPTY), null).receipts().isEmpty());

        var policy = RuleLoader.selected(GAME, home).snapshot(4, RuleLoader.Role.COORDINATOR);
        var next = original.run().reject(original.run().pending().id(), "重新预留").recover();
        var run = original.notebook().saveRun(original.id(), next.dispatch(original.revision(), policy.digest()));
        var selected = new Stage.Context(original.notebook(), GAME, home, run, 1, 80, original.revision());
        var replay = new ProofStage(ProofStageTest::synthetic).apply(selected, proposal(EMPTY), null);
        assertTrue(replay.gaps().isEmpty(), replay.gaps().toString());
        assertTrue(ProofStage.current(selected));

        choice.approve(choice.preview("MEMORY.md", "3"));
        assertFalse(ProofStage.current(selected));
        assertTrue(noTools().apply(selected, proposal(EMPTY), null).receipts().isEmpty());
        choice.revoke("MEMORY.md");
        assertFalse(ProofStage.current(selected));
        choice.useBundled();
        assertFalse(ProofStage.current(selected));
    }

    @Test void changingTheSourceDuringVerificationCannotPublishReceipts(@TempDir Path library) throws Exception {
        var c = start();
        approve(c);
        save(c, "lean/Solution.lean", SOLUTION);
        save(c, "lean/lake-manifest.json", MANIFEST);
        save(c, "lean/comparator.json", CONFIG);
        var stage = new ProofStage((root, inventory) -> {
            var outcome = synthetic(root, inventory);
            selectPrivateRules(library);
            return outcome;
        });
        var interrupted = stage.apply(c, proposal(EMPTY), null);
        assertTrue(interrupted.receipts().isEmpty());
        assertFalse(interrupted.gaps().isEmpty());
        new RuleSelection(GAME, home).useBundled();
        assertFalse(ProofStage.current(c));
    }

    @Test void anotherTheoremOnTheSameLineRequiresReviewEvenAfterAnEmptyReplyOrAPreviousPass() throws Exception {
        var c = firstOnly(SECOND);
        String stale = form(c).replace("全文核定=否", "全文核定=是");
        var gap = noTools().apply(c, proposal(BOTH), null);
        assertTrue(gap.requiresPlayer());
        assertTrue(gap.receipts().isEmpty());
        assertFalse(ProofStage.current(c));
        assertFalse(ReviewStage.proofs(c, new java.util.ArrayList<>()));
        assertThrows(IOException.class, () -> submit(c, stale));
        assertThrows(IOException.class, () -> submit(c, form(c).replace("全文核定=否", "全文核定=是")));
        assertTrue(noTools().apply(c, proposal(EMPTY), null).requiresPlayer());
        assertFalse(ProofStage.current(c));
        assertTrue(form(c).contains(SECOND));
        assertFalse(new ProofStage().context(c).contains("Example.second"));
        assertFalse(new ProofStage().context(c).contains(SECOND));

        // The player's approved name wins even though the same answer still proposes Example.second.
        save(c, "lean/Challenge.lean", CHALLENGE + HEADER_TWO + " := by sorry\n");
        save(c, "lean/Solution.lean", SOLUTION + HEADER_TWO + " := by rfl\n");
        save(c, "lean/comparator.json", CONFIG_TWO);
        submit(c, form(c).replace("全文核定=否", "全文核定=是")
                + "C2｜1｜" + SECOND + "｜无｜｜Proof 2｜Example.playerName\n");
        assertFalse(ProofStage.current(c));
        var stage = new ProofStage(ProofStageTest::synthetic);
        var evidence = stage.apply(c, proposal(BOTH), null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        var reviewed = ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).orElseThrow();
        var inventory = read(c, reviewed, "fixture", false);
        assertEquals(List.of("Example.identity", "Example.playerName"),
                inventory.claims().stream().map(Claim::target).toList());
        assertTrue(ProofStage.current(c));
        var report = new StepReport(c.revision(), COMPLETE, StepReport.Meaning.COMPLETE,
                COMPLETE, evidence.gaps(), evidence.receipts());
        assertEquals(5, c.run().finish(c.run().pending().id(), report).step());
    }

    @Test void aPlayerCanDismissAnExactFalsePositiveButTheOldPinDoesNotRevive() throws Exception {
        String aside = "Example in the introduction.";
        var c = firstOnly(aside);
        String incoming = BOTH.replace(SECOND, aside);
        assertTrue(noTools().apply(c, proposal(incoming), null).requiresPlayer());
        String confirm = form(c).replace("全文核定=否", "全文核定=是")
                .replace("已核对补项=", "已核对补项=2");
        assertThrows(IOException.class, () -> submit(c, confirm.replace("已核对补项=2", "已核对补项=1")));
        assertThrows(IOException.class, () -> submit(c, confirm.replace(aside, "Changed.")));
        submit(c, confirm);
        assertFalse(ProofStage.current(c));
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isPresent());
        var stage = new ProofStage(ProofStageTest::synthetic);
        var evidence = stage.apply(c, proposal(incoming.replace("Example.second", "Model.renamed")), null);
        assertTrue(evidence.gaps().isEmpty());
        assertTrue(ProofStage.current(c));
        assertTrue(noTools().apply(c, proposal(incoming.replace(aside, "the introduction.")), null).requiresPlayer());
        assertFalse(ProofStage.current(c));
    }

    @Test void anEmptyListCannotApproveAnUnreviewedManuscript() throws Exception {
        var c = start();
        var evidence = noTools().apply(c, proposal(EMPTY), null);
        assertFalse(evidence.requiresPlayer());
        assertTrue(evidence.gaps().getFirst().contains("非空 claims"));
        assertTrue(evidence.receipts().isEmpty());
        assertFalse(ProofStage.current(c));
    }

    private static ProofStage missingRuntime() {
        return emptyReplay(true);
    }

    private static ProofStage emptyReplay(boolean environmentUnavailable) {
        return new ProofStage((root, inventory) -> {
            byte[] bytes = JSON.writeValueAsBytes(inventory);
            byte[] replay = JSON.writeValueAsBytes(new Replay(inventory.revision(), inventory.session(), hash(bytes), List.of()));
            return new LocalProofVerifier.Outcome(
                    Formalization.verify(root, inventory.revision(), inventory.session(), bytes, replay),
                    bytes, replay, environmentUnavailable);
        });
    }

    private static Stage.Context retry(Stage.Context c, List<String> gaps) throws IOException {
        var report = new StepReport(c.revision(), "尚未完成。", StepReport.Meaning.INCOMPLETE,
                "尚未完成。", gaps, List.of(), gaps.size());
        var next = c.notebook().saveRun(c.id(), c.run().finish(c.run().pending().id(), report));
        assertEquals(ResearchRun.Action.RETRY, next.history().getLast().action());
        var run = c.notebook().saveRun(c.id(), next.dispatch(c.revision(), c.run().pending().rulesVersion()));
        return new Stage.Context(c.notebook(), c.home(), c.profile(), run, c.edition(), c.targetPercent(), c.revision());
    }

    @ParameterizedTest
    @CsvSource({"full,n 为自然数；", "full,n 为自然数；n 为自然数",
            "sources,n 为自然数；", "sources,n 为自然数；n 为自然数",
            "cached,n 为自然数；", "cached,n 为自然数；n 为自然数"})
    void badPremiseListsReturnToTheModelBeforeAutomaticInstallation(String mode, String premises) throws Exception {
        var c = start(BODY + "\n" + SECOND);
        var data = (ObjectNode) JSON.readTree(WITH_DRAFT);
        var second = data.withArray("claims").addObject().put("line", 2).put("statement", SECOND)
                .put("target", "Example.playerName").put("premises", premises).put("evidenceLine", 2);
        var declarations = data.withArray("declarations");
        declarations.addObject().put("target", "Example.playerName")
                .put("statement", ": (2 : Nat) = 2").put("proof", "rfl");
        boolean sources = mode.equals("sources");
        if (sources) data.remove("declarations");
        var files = sources ? new ProofSources(CHALLENGE + HEADER_TWO + " := by sorry\n",
                SOLUTION + HEADER_TWO + " := by rfl\n") : null;
        Stage.Answer answer;
        if (mode.equals("cached")) {
            // Seed a prefix written before the premises check, bypassing today's reply validation.
            var rows = List.of(new ClaimDesk.Row("V1C1", List.of(1), BODY, "无", "正文第 1 行", "Example.identity"),
                    new ClaimDesk.Row("V1C2", List.of(2), SECOND, premises, "正文第 2 行", "Example.playerName"));
            ClaimDesk.propose(c.notebook(), c.id(), 1, home, rows);
            String rules = c.run().pending().rulesVersion();
            ProofBatchStore.save(c, rules, rows, JSON.createArrayNode().add(declarations.get(0)));
            String key = ProofBatchStore.load(c, rules, rows).key().substring(0, 16);
            c = retry(c, List.of("已暂存第 1 项。"));
            var hint = noTools().context(c);
            assertTrue(hint.contains("第 2 项") && hint.contains("premises"), hint);
            assertFalse(hint.contains("start=2"));
            var batch = (ObjectNode) JSON.readTree(EMPTY);
            batch.putObject("proofBatch").put("key", key).put("start", 2).putArray("items")
                    .addObject().put("statement", ": (2 : Nat) = 2").put("proof", "rfl");
            answer = new Stage.Answer(batch, "test", false);
        } else {
            String error = assertThrows(IOException.class, () -> ProofSubmission.validate(data, sources)).getMessage();
            assertTrue(error.contains("第 2 项") && error.contains("premises"), error);
            answer = new Stage.Answer(data, "test", false, Instant.EPOCH, Instant.EPOCH,
                    false, StepReport.Meaning.COMPLETE, List.of(), files);
        }
        var rejected = noTools().applyAutomatic(c, answer, List.of());
        assertFalse(rejected.requiresPlayer());
        assertTrue(rejected.receipts().isEmpty());
        assertTrue(rejected.gaps().stream().anyMatch(g -> g.contains("第 2 项") && g.contains("premises")),
                rejected.gaps().toString());
        assertTrue(c.notebook().store().readEvidence(c.id(), CANDIDATE).isEmpty());
        assertTrue(c.notebook().store().readEvidence(c.id(), CLAIMS).isEmpty());
        for (String path : INPUT_FILES) assertTrue(c.notebook().store().readEvidence(c.id(), path).isEmpty());

        c = retry(c, rejected.gaps());
        String correction = sources ? ProofStage.sourceContext(c) : noTools().context(c);
        assertTrue(correction.contains("第 2 项") && correction.contains("premises"), correction);
        assertFalse(correction.contains(premises));
        second.put("premises", "无");
        ProofSubmission.validate(data, sources);
        var fixed = new Stage.Answer(data, "fixed", false, Instant.EPOCH, Instant.EPOCH,
                false, StepReport.Meaning.COMPLETE, List.of(), files);
        var resumed = emptyReplay(false).applyAutomatic(c, fixed, List.of());
        assertFalse(resumed.requiresPlayer(), resumed.gaps().toString());
        assertEquals(List.of(StepReport.Check.INVENTORY),
                resumed.receipts().stream().map(StepReport.Receipt::check).toList());
        assertEquals("无", ClaimDesk.automatic(c.notebook(), c.id(), 1, home).orElseThrow().rows().get(1).premises());
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"1000,true", "1001,true", "1001,false", "4096,false"})
    void largeInventoriesReachTheVerifierOnlyWhenProofsAreSubmitted(int count, boolean proofs) throws Exception {
        var book = new Notebook(GAME, home, home.resolve("collection"));
        String id = book.start(book.topics().add("Identity", "Check equalities.").id(), LOCK, 2).id();
        book.saveDraft(id, "Identity", BODY);
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 2).instruct("all", "逐项覆盖全文。"));
        var reply = JSON.createObjectNode().put("status", proofs ? "COMPLETE" : "INCOMPLETE");
        String summary = proofs ? COMPLETE : "尚未给出证明。";
        reply.put("summary", summary).put("quote", summary).putArray("gaps");
        var data = reply.putObject("data");
        var claims = data.putArray("claims");
        var declarations = proofs ? data.putArray("declarations") : null;
        for (int i = 1; i <= count; i++) {
            claims.addObject().put("line", 1).put("statement", BODY).put("target", "T" + i)
                    .put("premises", "无").put("evidenceLine", 1);
            if (proofs) declarations.addObject().put("target", "T" + i)
                    .put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        }
        var requests = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                requests.add(request);
                return reply.toString();
            }
        };
        try (var pilot = new ResearchPilot(book, GAME, home, 1, Map.of(4, missingRuntime()), ignored -> { })) {
            pilot.start(ready, 80, Stage.revisionOf(book, id), channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        var reopened = new Notebook(GAME, home, home.resolve("collection"));
        var run = reopened.run(id).orElseThrow();
        assertEquals(proofs ? 1 : 2, requests.size());
        assertEquals(proofs ? ResearchRun.Status.BLOCKED : ResearchRun.Status.LIMIT, run.status());
        assertEquals(4, run.step());
        var report = run.history().getLast().report();
        assertEquals(proofs ? List.of(StepReport.Check.INVENTORY) : List.of(),
                report.receipts().stream().map(StepReport.Receipt::check).toList());
        assertEquals(proofs, ClaimDesk.automatic(reopened, id, 1, home).isPresent());
        assertTrue(ClaimDesk.reviewed(reopened, id, 1, home).isEmpty());
        String form = ClaimDesk.template(reopened, id, 1, GAME, home);
        assertEquals(count, form.lines().filter(line -> line.startsWith("V1C")).count());
        assertEquals(proofs, reopened.store().readEvidence(id, CANDIDATE).isPresent());
    }

    @Test void onlyACompleteSubmissionAdvancesToLocalVerification() throws Exception {
        var book = new Notebook(GAME, home, home.resolve("collection"));
        String id = book.start(book.topics().add("Identity", "Check an equality.").id(), LOCK, 6).id();
        book.saveDraft(id, "Identity", BODY);
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 6).instruct("all", "逐项覆盖全文。"));
        var inputs = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(4, step);
                assertTrue(message.instructions().contains("用自己的话说明本版全文的形式化覆盖情况"));
                assertTrue(book.store().readEvidence(id, CANDIDATE).isEmpty());
                inputs.add(message.input());
                var data = (ObjectNode) JSON.readTree(WITH_DRAFT);
                switch (inputs.size()) {
                    case 1 -> data.remove("declarations");
                    case 2 -> data.putArray("declarations");
                    case 3 -> ((ObjectNode) data.get("declarations").get(0)).put("proof", "private-invalid-tactic");
                    case 4, 5 -> { }
                    default -> fail("Missing runtime must stop requests");
                }
                boolean claimsComplete = inputs.size() >= 4;
                String summary = switch (inputs.size()) {
                    case 4 -> "仅完成有限样例的核对。";
                    case 5 -> COMPLETE;
                    default -> "本轮尚未完成。";
                };
                var reply = JSON.createObjectNode().put("status", claimsComplete ? "COMPLETE" : "INCOMPLETE")
                        .put("summary", summary).put("quote", summary);
                var gaps = reply.putArray("gaps");
                if (!claimsComplete) gaps.add("private-gap");
                if (inputs.size() == 4) gaps.add("尚未证明一般情形");
                reply.set("data", data);
                return reply.toString();
            }
        };
        try (var pilot = new ResearchPilot(book, GAME, home, 1, Map.of(4, missingRuntime()), ignored -> { })) {
            var stopped = pilot.start(ready, 80, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.BLOCKED, stopped.status());
            assertEquals(4, stopped.step());
            assertEquals(5, stopped.used());
            assertEquals(ResearchRun.Action.BLOCK, stopped.history().getLast().action());
            assertTrue(stopped.history().stream().filter(e -> e.action() == ResearchRun.Action.RETRY)
                    .allMatch(e -> e.report().receipts().isEmpty()));
            assertEquals(List.of(StepReport.Check.INVENTORY), stopped.history().getLast().report().receipts()
                    .stream().map(StepReport.Receipt::check).toList());
        }
        assertEquals(5, inputs.size());
        assertTrue(inputs.get(1).contains("仅有结论清单"));
        assertTrue(inputs.get(2).contains("declarations 数量"));
        assertTrue(inputs.get(3).contains("第 1 项") && inputs.get(3).contains("proof"));
        assertTrue(inputs.get(4).contains("尚未明确完成全文形式化"));
        assertTrue(inputs.stream().noneMatch(input -> input.contains("private-")));
        assertTrue(book.store().readCommittedEvidence(id, CANDIDATE, 1 << 20).isPresent());
        assertTrue(book.store().readEvidence(id, CLAIMS).isPresent());
        assertTrue(ClaimDesk.automatic(book, id, 1, home).isPresent());
        assertTrue(ClaimDesk.reviewed(book, id, 1, home).isEmpty());
    }

    @Test void anIncompleteCoverageCheckCannotStartReplayEvenOnAnApprovedList() throws Exception {
        var c = start();
        approve(c);
        var answer = new Stage.Answer(JSON.readTree(EMPTY), "review", false, Instant.EPOCH, Instant.EPOCH,
                false, StepReport.Meaning.INCOMPLETE);
        var result = noTools().apply(c, answer, null);
        assertFalse(result.requiresPlayer());
        assertFalse(result.gaps().isEmpty());
        assertTrue(result.receipts().isEmpty());
        assertTrue(c.notebook().store().readEvidence(c.id(), CLAIMS).isEmpty());
        assertFalse(ProofStage.current(c));
    }

    private static final String CONFIG_TWO = CONFIG.replace("\"Example.identity\"",
            "\"Example.identity\",\"Example.playerName\"");

    // Synthetic kernel and Comparator observations. No executable or model is contacted.
    private static LocalProofVerifier.Outcome synthetic(Path root, Inventory inventory) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(inventory);
        String statement = hash(HEADER.getBytes(UTF_8));
        assertEquals(statement, inventory.claims().getFirst().statementSha256());
        var target = new Target("C1", "Example.identity", statement, true, true, true, true, false, List.of(), List.of());
        boolean pair = inventory.claims().size() == 2;
        var targets = pair ? List.of(target, new Target("C2", "Example.playerName", hash(HEADER_TWO.getBytes(UTF_8)),
                true, true, true, true, false, List.of(), List.of())) : List.of(target);
        String challenge = pair ? CHALLENGE + HEADER_TWO + " := by sorry\n" : CHALLENGE;
        String solution = pair ? SOLUTION + HEADER_TWO + " := by rfl\n" : SOLUTION;
        String config = pair ? CONFIG_TWO : CONFIG;
        var runs = List.of(Tool.LEAN, Tool.COMPARATOR).stream().map(tool -> {
            boolean lean = tool == Tool.LEAN;
            var inputs = new Inputs(LOCK, hash(MANIFEST.getBytes(UTF_8)), "Challenge", hash(challenge.getBytes(UTF_8)),
                    "Solution", hash(solution.getBytes(UTF_8)), lean ? "" : hash(config.getBytes(UTF_8)));
            return new Run(tool, inputs, lean ? "4.10.0" : "synthetic", "5.0", "Linux", "Linux", true,
                    true, true, lean ? List.of("lean", "Solution.lean") : List.of("comparator", "--json"),
                    "synthetic", 0, false, targets);
        }).toList();
        byte[] replay = JSON.writeValueAsBytes(new Replay(inventory.revision(), inventory.session(), hash(bytes), runs));
        return new LocalProofVerifier.Outcome(Formalization.verify(root, inventory.revision(), inventory.session(), bytes, replay),
                bytes, replay);
    }
}
