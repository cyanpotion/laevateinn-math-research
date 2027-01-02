package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Version;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.Color;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioResearchTest {
    @TempDir Path home;
    private static final Set<String> LOCAL = Set.of("manual_review", "target_rate", "pin_lean", "record_submission",
            "prepare_submission", "help_submit", "preprint_open", "signed_copy", "auto_start", "reconcile");

    @Test void openingNotesCanSetGoalsAndPinLeanButCannotOpenAssistantsOrRegister() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            assertEquals(Set.of(), paint(canvas, s));
            s.paper = new Paper("p", "问题", home, List.of());
            s.kind = Notebook.Kind.NOTES;
            s.run = ResearchRun.start("p", 1);
            assertEquals(Set.of("timeline", "step_rules", "proof_status", "pause", "target_rate", "pin_lean",
                    "auto_start"), paint(canvas, s));
            s.edition = 1;
            assertEquals(Set.of("timeline", "step_rules", "proof_status"), paint(canvas, s));
        }
    }

    @Test void idleStepSevenCanReopenTheAuditWithoutRemovingPauseOrStartingRequests() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.paper = paper();
            s.edition = 2;
            s.kind = Notebook.Kind.NOTES;
            var sent = ResearchRun.start("p", 6, 1).dispatch("v1", "rules");
            s.run = LegacySkip.skip(sent.finish(sent.pending().id(), StepReport.unverified("v1", "未核验")));
            var canvas = new StudioCanvas();
            var actions = paint(canvas, s);
            assertTrue(actions.containsAll(Set.of("manual_review", "pause", "auto_start")));
            assertFalse(actions.contains("pin_lean"));
            assertNull(s.run.pending());
            s.run = s.run.dispatch("v1", "rules");
            assertFalse(paint(canvas, s).contains("manual_review"));
        }
    }

    @Test void savedPapersAllowPreparationAndRegistrationOnlyOnLatestRecognizedEdition() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = paper();
            s.edition = 3;
            assertEquals(Set.of(), paint(canvas, s));
            s.kind = Notebook.Kind.COMPLETED;
            s.edition = 2;
            assertEquals(Set.of(), paint(canvas, s));
            s.run = ResearchRun.start("other", 7);
            assertEquals(Set.of(), paint(canvas, s));
            s.run = ResearchRun.start("p", 7);
            s.edition = 1;
            assertEquals(Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions"), paint(canvas, s));
            s.edition = 2;
            assertEquals(Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions",
                    "record_submission", "prepare_submission", "help_submit"), paint(canvas, s));
            s.kind = Notebook.Kind.IMPORTED;
            assertEquals(Set.of(), paint(canvas, s));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void submissionRowHighlightsOnlyPreparationAndKeepsEqualButtonSpacing(boolean signed) throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.paper = paper();
            s.kind = Notebook.Kind.COMPLETED;
            s.run = ResearchRun.start("p", 7);
            s.edition = 2;
            s.articleArchive = signed;
            var actual = new StudioCanvas();
            paint(actual, s);
            var expected = new StudioCanvas();
            paint(expected, () -> {
                if (signed) {
                    expected.button("submissions", "投稿记录", 82, 600, 174, 48, false, false);
                    expected.button("record_submission", "登记投稿", 274, 600, 174, 48, false, true);
                    expected.button("prepare_submission", "准备投稿包", 466, 600, 174, 48, true, true);
                    expected.button("signed_copy", "导出署名稿", 658, 600, 174, 48, false, true);
                } else {
                    expected.button("submissions", "投稿记录", 82, 600, 228, 48, false, false);
                    expected.button("record_submission", "登记投稿", 343, 600, 228, 48, false, true);
                    expected.button("prepare_submission", "准备投稿包", 604, 600, 228, 48, true, true);
                }
            });
            assertEquals(expected.controls, actual.controls.stream().filter(c -> c.y() == 600).toList());
            assertArrayEquals(expected.frame.getRGB(82, 600, 750, 51, null, 0, 750),
                    actual.frame.getRGB(82, 600, 750, 51, null, 0, 750));
            // Round-trip the button centers through an 800 × 500 client window.
            for (var button : expected.controls) {
                int x = (button.x() + button.w() / 2) * 800 / actual.frame.getWidth();
                int y = (button.y() + button.h() / 2) * 500 / actual.frame.getHeight();
                assertEquals(button.id(), actual.hit(x * actual.frame.getWidth() / 800, y * actual.frame.getHeight() / 500));
            }
            s.edition = 1;
            var historical = paint(actual, s);
            assertEquals(signed ? Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions", "signed_copy")
                    : Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions"), historical);
            assertEquals(new StudioCanvas.Control("submissions", 82, 600, 228, 48, false), actual.find("submissions"));
            if (signed) assertEquals(new StudioCanvas.Control("signed_copy", 604, 600, 228, 48, true),
                    actual.find("signed_copy"));
        }
    }

    @Test void narrowWindowExposesPreparationButNeitherRemoteCommandCanTriggerIt() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.start(notebook.topics().add("Tree", "Which path?").id(), "stable").id();
        notebook.saveDraft(id, "Tree", "Let T be a finite tree.");
        try (var s = new ResearchSession(home, profile, false)) {
            s.readerWindowWidth(800);
            for (var action : List.of("library", "book_0", "research_record")) {
                s.execute("press", JSON.createObjectNode().put("id", action));
            }
            var prepare = s.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals("prepare_submission")).findFirst().orElseThrow();
            assertTrue(prepare.path("nativeOnly").asBoolean());
            assertEquals(718, prepare.path("x").asInt());
            assertEquals(624, prepare.path("y").asInt());
            assertThrows(IllegalArgumentException.class, () ->
                    s.execute("press", JSON.createObjectNode().put("id", "prepare_submission")));
            var click = JSON.createObjectNode().put("x", prepare.get("x").intValue())
                    .put("y", prepare.get("y").intValue());
            assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", click));
            assertFalse(s.state().path("busy").asBoolean());
            assertEquals(ResearchSession.Screen.RESEARCH, s.screen);
        }
    }

    @Test void onlyActionableCheckpointsOnCurrentNotesOfferManualDecisions() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = paper();
            var sent = ResearchRun.start("p", 1, 1).dispatch("revision", "rules");
            String id = sent.pending().id();
            var collision = sent.finish(id, new StepReport("revision", "已有相同结论", StepReport.Meaning.COLLISION,
                    "已有相同结论", List.of(), List.of(new StepReport.Receipt(
                    StepReport.Check.OVERLAP, "revision", "review", "Section 2"))));
            var limit = sent.finish(id, StepReport.unverified("revision", "待补充"));
            var blocked = sent.reject(id, "无法完成");
            assertEquals("处理撞题", StudioResearch.decisionLabel(collision));
            assertEquals("调整轮次", StudioResearch.decisionLabel(limit));
            assertEquals("查看阻碍", StudioResearch.decisionLabel(blocked));
            for (var run : List.of(collision, limit, blocked)) {
                var hint = StudioResearch.guidance(run, false, true);
                assertTrue(hint.contains(StudioResearch.decisionLabel(run)), hint);
                assertFalse(hint.contains("处理研究") || hint.contains("已解除") || hint.contains("重新授权"));
                s.run = run;
                s.edition = 2;
                s.kind = Notebook.Kind.NOTES;
                assertEquals(Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions",
                        "record_submission", "prepare_submission", "help_submit", "manual_review", "target_rate", "pin_lean"),
                        paint(canvas, s));
                s.edition = 1;
                assertEquals(Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions"), paint(canvas, s));
                s.edition = 2;
                s.kind = Notebook.Kind.COMPLETED;
                assertEquals(Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions",
                        "record_submission", "prepare_submission", "help_submit"), paint(canvas, s));
            }
            s.kind = Notebook.Kind.NOTES;
            s.run = collision.abandon();
            assertEquals(Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions",
                    "record_submission", "prepare_submission", "help_submit"), paint(canvas, s));
            s.run = limit.extend();
            assertTrue(paint(canvas, s).contains("auto_start"));
            for (var run : List.of(sent, sent.uncertain(id))) {
                s.run = run;
                assertEquals(Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions",
                        "record_submission", "prepare_submission", "help_submit", "target_rate", "pin_lean", "pause", "reconcile"),
                        paint(canvas, s));
                s.edition = 1;
                assertFalse(paint(canvas, s).contains("reconcile"));
                s.edition = 2;
                s.progress = "正在讨论";
                assertFalse(paint(canvas, s).contains("reconcile"));
                s.progress = "";
                s.run = run.pause();
                assertEquals(Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions",
                        "record_submission", "prepare_submission", "help_submit", "target_rate", "pin_lean", "resume"), paint(canvas, s));
            }
        }
    }

    @Test void automaticWorkRequiresTheSelectedCurrentNotesAndAnIdleReadyPaper() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = paper();
            s.edition = 2;
            s.kind = Notebook.Kind.NOTES;
            for (int step = 1; step <= 7; step++) {
                s.run = ResearchRun.start("p", step);
                assertTrue(paint(canvas, s).contains("auto_start"));
            }
            s.progress = "正在讨论";
            assertFalse(paint(canvas, s).contains("auto_start"));
            s.progress = "";
            s.edition = 1;
            assertFalse(paint(canvas, s).contains("auto_start"));
            s.edition = 2;
            s.kind = Notebook.Kind.IMPORTED;
            assertFalse(paint(canvas, s).contains("auto_start"));
            s.kind = Notebook.Kind.NOTES;
            var ready = ResearchRun.start("p", 1);
            var sent = ResearchRun.start("p", 7, 1).dispatch("version", "rules");
            var closed = sent.finish(sent.pending().id(), StepReport.unverified("version", "待核")).skip();
            for (var run : List.of(ResearchRun.start("p", 0), ResearchRun.start("other", 1), ready.pause(),
                    ready.stop(), closed)) {
                s.run = run;
                assertFalse(paint(canvas, s).contains("auto_start"), run.toString());
            }
        }
    }

    @Test void neitherRemoteCommandCanAuthorizeAnUnwrittenPaper() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.start(notebook.topics().add("Tree", "Which path?").id(), "stable").id();
        var before = notebook.run(id).orElseThrow();
        try (var s = new ResearchSession(home, profile, false)) {
            for (var action : List.of("library", "book_0", "research_record")) {
                s.execute("press", JSON.createObjectNode().put("id", action));
            }
            var starts = s.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals("auto_start")).toList();
            assertEquals(1, starts.size());
            var start = starts.getFirst();
            assertTrue(start.path("nativeOnly").asBoolean());
            assertThrows(IllegalArgumentException.class, () ->
                    s.execute("press", JSON.createObjectNode().put("id", "auto_start")));
            var click = JSON.createObjectNode().put("x", start.get("x").intValue()).put("y", start.get("y").intValue());
            assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", click));
            assertFalse(s.state().path("busy").asBoolean());
            assertEquals(before, notebook.run(id).orElseThrow());
        }
    }

    @Test void onlyALiveActivityFromThisTurnShowsWaitingForAReply() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.paper = paper();
            s.kind = Notebook.Kind.NOTES;
            s.edition = 2;
            var pending = ResearchRun.start("p", 1).dispatch("v2", "rules");
            s.run = pending;
            String line = "第 1 步 · 第 1 组 · 第 1 轮 · 检索文献";
            assertProgressStatus(s, true, line, "等待回复", false);
            assertProgressStatus(s, false, line, "原请求待核对", true);
            for (String stale : List.of("", "等待调度", line.replace("1 步", "2 步"), line.replace("1 组", "2 组"),
                    line.replace("1 轮", "2 轮"), line.replace("检索文献", " "))) {
                assertProgressStatus(s, true, stale, "原请求待核对", false);
            }
            s.progress = "正在讨论";
            assertProgressStatus(s, false, "", "原请求待核对", false);
            s.progress = "";
            s.edition = 1;
            assertProgressStatus(s, false, "", "原请求待核对", false);
            s.edition = 2;
            s.run = pending.uncertain(pending.pending().id());
            assertProgressStatus(s, true, line, "原请求待核对", false);
            assertEquals(pending.pending(), s.run.pending());
            assertEquals(0, s.run.used());
        }
    }

    private static void assertProgressStatus(ResearchSession s, boolean active, String line, String label,
                                             boolean reconcile) throws IOException {
        var actual = new StudioCanvas();
        var actions = paint(actual, () -> StudioResearch.paint(actual, s, active, line));
        assertEquals(reconcile, actions.contains("reconcile"));
        assertFalse(actions.contains("auto_start"));
        var expected = new StudioCanvas();
        paint(expected, () -> expected.lines("第 1 步  ·  " + label, 83, 293, 318, 18, 1, new Color(0x143e37)));
        assertArrayEquals(expected.frame.getRGB(83, 278, 318, 27, null, 0, 318),
                actual.frame.getRGB(83, 278, 318, 27, null, 0, 318));
    }

    @Test void activeAutomationCannotRestartAndKeepsPauseAndDecisionControlsReachable() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = paper();
            s.kind = Notebook.Kind.NOTES;
            s.edition = 2;
            var ready = ResearchRun.start("p", 4);
            var sent = ready.dispatch("version", "rules");
            String progress = "第 4 步 · 第 1 组 · 第 1 轮 · " + "正在核对草稿。".repeat(200);
            for (var run : List.of(ready, sent, sent.uncertain(sent.pending().id()), sent.pause(),
                    sent.reject(sent.pending().id(), "本机依赖待核实"))) {
                s.run = run;
                var ids = paint(canvas, () -> StudioResearch.paint(canvas, s, true, progress));
                assertFalse(ids.contains("auto_start"));
                assertFalse(ids.contains("reconcile"));
                assertTrue(ids.contains(switch (run.status()) {
                    case BLOCKED -> "manual_review";
                    case PAUSED -> "resume";
                    default -> "pause";
                }));
                for (int y = 230; y <= 277; y++) {
                    for (int x = 850; x < canvas.frame.getWidth(); x++) {
                        if (canvas.frame.getRGB(x, y) != 0) fail("自动研究进展越界");
                    }
                }
            }
        }
    }

    @Test void progressLinksTheReviewEditAndItsProofToTheRightEdition() throws IOException {
        String first = "v1-" + "a".repeat(64), second = "v2-" + "b".repeat(64);
        var proof = ResearchRun.start("p", 4).dispatch(first, "rules");
        var review = proof.finish(proof.pending().id(), checkedProof(first)).dispatch(first, "rules");
        var edit = new StepReport(second, "private", StepReport.Meaning.INCOMPLETE, "private",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
        var ready = review.finish(review.pending().id(), second, edit);
        var pending = ready.dispatch(second, "rules");
        String caption = "第 5 步修订为第 2 版，回到第 4 步补证。";
        assertEquals(caption, StudioResearch.proofCaption(ready, 2));
        assertEquals("", StudioResearch.proofCaption(ready, 1));
        assertEquals("", StudioResearch.proofCaption(ready.dispatch("v2-" + "c".repeat(64), "rules"), 2));
        assertEquals("", StudioResearch.proofCaption(pending.pause(), 2));
        assertEquals("", StudioResearch.proofCaption(ResearchRun.start("p", 5).dispatch(second, "rules"), 2));
        var retry = pending.finish(pending.pending().id(), StepReport.unverified(second, "private"));
        assertEquals(caption, StudioResearch.proofCaption(retry.dispatch(second, "rules"), 2));
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.paper = paper();
            s.kind = Notebook.Kind.NOTES;
            s.edition = 2;
            s.run = pending;
            assertProofProgress(s, caption, "第 4 步 · 第 1 组 · 第 2 轮 · 独立复核全文、证明和本机执行结果");
            assertProofProgress(s, caption, "第 4 步 · 第 1 组 · 第 2 轮 · 沿用第 2 版核验记录，正在独立复核全文和证明");
            s.run = pending.finish(pending.pending().id(), checkedProof(second)).dispatch(second, "rules");
            assertProofProgress(s, "第 2 版已通过第 4 步，第 5 步同版审稿。", "第 5 步 · 第 1 组 · 第 2 轮 · 独立只读复核与公开检索");
        }
    }

    @Test void auditAndSupplementaryReviewEditsBothReturnToProofFromStepSix() throws IOException {
        String eighth = "v8-" + "8".repeat(64), ninth = "v9-" + "9".repeat(64), tenth = "v10-" + "a".repeat(64);
        var proof = ResearchRun.start("p", 4, 2).dispatch(eighth, "rules");
        var review = proof.finish(proof.pending().id(), checkedProof(eighth));
        for (String reader : List.of("first", "second")) {
            var sent = review.dispatch(eighth, "rules");
            var checks = StepReport.required(5).stream()
                    .map(check -> new StepReport.Receipt(check, eighth, reader, reader + check.name())).toList();
            review = sent.finish(sent.pending().id(), new StepReport(eighth, "已完成。", StepReport.Meaning.COMPLETE,
                    "已完成。", List.of(), checks));
        }
        assertEquals(6, review.step());
        var audit = review.dispatch(eighth, "rules");
        var reference = new StepReport.Receipt(StepReport.Check.COMMIT, ninth, "reference-audit-git",
                "sha256:" + "b".repeat(64));
        var edit = new StepReport(ninth, "private", StepReport.Meaning.INCOMPLETE, "private",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(reference), 1);
        var check = audit.finish(audit.pending().id(), ninth, edit);
        assertEquals("第 6 步修订为第 9 版，回到第 4 步补证。", StudioResearch.proofCaption(check, 9));
        var checking = check.dispatch(ninth, "rules");
        var supplementary = checking.finish(checking.pending().id(), checkedProof(ninth));
        assertEquals(6, supplementary.step());
        assertEquals("", StudioResearch.proofCaption(supplementary, 9));

        // Supplementary review uses the step-five rubric but settles a step-six reservation.
        // The saved revision carries local gaps, without a citation commit or a passing review.
        var sent = supplementary.dispatch(ninth, "rules");
        var gaps = List.of("private 第 5 步", ResearchRun.REVISION_PROOF_GAP);
        var revised = new StepReport(tenth, "private", StepReport.Meaning.INCOMPLETE, "private", gaps, List.of(), 2);
        var capped = sent.finish(sent.pending().id(), tenth, revised);
        assertEquals(ResearchRun.Status.LIMIT, capped.status());
        String link = "第 9 版已通过第 4 步全文核验。第 6 步修稿后，第 10 版待补验。";
        assertTrue(StudioTimeline.report(capped).contains(link));
        var proofLimit = capped.extend();
        assertEquals(4, proofLimit.step());
        assertEquals(ResearchRun.Status.LIMIT, proofLimit.status());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var ready = mapper.readValue(mapper.writeValueAsBytes(proofLimit.extend()), ResearchRun.class);
        var pending = ready.dispatch(tenth, "rules");
        var retry = pending.finish(pending.pending().id(), StepReport.unverified(tenth, "private"));
        var again = retry.dispatch(tenth, "rules");
        assertEquals(6, again.proofRevisionStep());
        String caption = "第 6 步修订为第 10 版，回到第 4 步补证。";
        for (var run : List.of(ready, pending, retry, again)) {
            assertEquals(caption, StudioResearch.proofCaption(run, 10));
            assertEquals("", StudioResearch.proofCaption(run, 9));
            String history = StudioTimeline.report(run);
            assertTrue(history.contains(link));
            assertFalse(history.contains("第 5 步修稿后") || history.contains("private") || history.contains(tenth));
        }
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var editions = new ArrayList<Version>();
            for (int n = 1; n <= 10; n++) editions.add(new Version(n, home.resolve(n + ".tex"), Optional.empty()));
            s.paper = new Paper("p", "稿件", home, editions);
            s.kind = Notebook.Kind.NOTES;
            s.edition = 10;
            s.run = pending;
            assertProofProgress(s, caption, "第 4 步 · 第 2 组 · 第 1 轮 · 独立复核全文、证明和本机执行结果");
        }
        var returned = again.finish(again.pending().id(), checkedProof(tenth));
        assertEquals(6, returned.step());
        assertFalse(StudioTimeline.report(returned).contains(link));
        assertEquals("", StudioResearch.proofCaption(ready.dispatch("v10-" + "d".repeat(64), "rules"), 10));
        var quoted = new StepReport(tenth, "private", StepReport.Meaning.INCOMPLETE, "private", gaps, List.of());
        assertFalse(StudioTimeline.report(sent.finish(sent.pending().id(), tenth, quoted)).contains(link));
    }

    private static StepReport checkedProof(String revision) {
        String done = "本版全文所有数学结论均已完成形式化证明。";
        var checks = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "local", check.name())).toList();
        return new StepReport(revision, done, StepReport.Meaning.COMPLETE, done, List.of(), checks)
                .withOpinion(4, UUID.randomUUID(), "a".repeat(64));
    }

    private static void assertProofProgress(ResearchSession s, String caption, String activity) throws IOException {
        var actual = new StudioCanvas();
        assertTrue(paint(actual, () -> StudioResearch.paint(actual, s, true, activity)).contains("pause"));
        var expected = new StudioCanvas();
        paint(expected, () -> {
            String text = caption + " 自动研究中 · " + activity;
            expected.lines(text, 210, 247, 608, 16, 3, new Color(0x143e37));
        });
        assertTrue(java.util.Arrays.stream(expected.frame.getRGB(210, 279, 608, 24, null, 0, 608))
                .allMatch(pixel -> pixel == 0));
        // The step and status below the progress panel start at y=278.
        assertArrayEquals(expected.frame.getRGB(210, 231, 608, 47, null, 0, 608),
                actual.frame.getRGB(210, 231, 608, 47, null, 0, 608));
        var desk = new StudioCanvas();
        desk.g = desk.frame.createGraphics();
        try {
            StudioDesk.activeControls(desk, s.run, s.edition, activity);
        } finally {
            desk.g.dispose();
        }
        paint(expected, () -> expected.text(caption, 764, 660, 17, new Color(0x52665c)));
        assertArrayEquals(expected.frame.getRGB(764, 640, 594, 28, null, 0, 594),
                desk.frame.getRGB(764, 640, 594, 28, null, 0, 594));
    }

    @Test void explainsTheRemainingChoicesWithoutTreatingASkipAsApproval() {
        var pending = ResearchRun.start("p", 7, 1).dispatch("revision", "rules");
        assertTrue(StudioResearch.guidance(pending, false, true).contains("预留"));
        var limit = pending.finish(pending.pending().id(), StepReport.unverified("revision", "未核对"));
        assertTrue(StudioResearch.guidance(limit, false, true).contains("续组、停下或跳过"));
        assertTrue(StudioResearch.guidance(limit, false, true).contains("「选择=续组」沿用开题的 1 轮"));
        assertTrue(StudioResearch.guidance(limit.pause(), false, true).contains("恢复研究后"));
        String historical = StudioResearch.guidance(limit, true, false);
        assertTrue(historical.contains("最新版"));
        assertFalse(historical.contains("处理研究"));
        assertTrue(StudioResearch.guidance(limit.skip(), false, false).contains("第 7 步仍未核验"));
        assertEquals("第2组　已计 0/1 轮", StudioResearch.attempts(limit.extend()));
    }

    @Test void aCustomGrantIsOfferedOnlyAtAPaperLimitAndTheNextPlainGrantUsesTheOpeningDefault() {
        var pending = ResearchRun.start("p", 4, 1).dispatch("v1", "rules");
        var limit = pending.finish(pending.pending().id(), StepReport.unverified("v1", "未核验"));
        String hint = StudioResearch.guidance(limit, false, true);
        assertTrue(hint.contains("首行填「选择=续组 3」只给下一组 3 轮"));
        assertTrue(hint.contains("全文结论"));
        var ready = StudioReview.apply(limit, StudioReview.template(limit).replaceFirst("选择=", "选择=续组 3"));
        assertEquals("第2组　已计 0/3 轮", StudioResearch.attempts(ready));
        assertTrue(StudioResearch.guidance(ready, false, true).contains("第 4 步已续组 3 轮"));

        var batch = ResearchRun.start("p", 0, 1).dispatch("v1", "rules");
        var batchLimit = batch.finish(batch.pending().id(), StepReport.unverified("v1", "未核验"));
        for (var run : List.of(batchLimit, limit.pause(), pending, ready)) {
            assertFalse(StudioResearch.guidance(run, false, true).contains("选择=续组 3"));
            assertFalse(StudioTimeline.report(run).contains("选择=续组 3"));
        }
        var group = ready;
        for (int used = 1; used <= 3; used++) {
            var sent = group.dispatch("v1", "rules");
            var blocked = sent.interrupted(sent.pending().id(), "断线");
            assertEquals(used == 3, StudioResearch.guidance(blocked, false, true).contains("已达上限"));
            assertEquals(used == 3, StudioTimeline.report(blocked).contains("继续前还须决定"));
            group = blocked.recover();
        }
        assertEquals("第2组　已计 3/3 轮", StudioResearch.attempts(group));
        assertTrue(StudioResearch.guidance(group, false, true).contains("沿用开题的 1 轮"));
        var next = StudioReview.apply(group, StudioReview.template(group).replaceFirst("选择=", "选择=续组"));
        assertEquals("第3组　已计 0/1 轮", StudioResearch.attempts(next));
    }

    @Test void historicalRecordsKeepFinalDecisionsAndNeverSuggestResumingAClosedPaper() {
        var attempt = ResearchRun.start("p", 7, 1).dispatch("version", "rules");
        var shelf = attempt.finish(attempt.pending().id(), StepReport.unverified("version", "未核实")).skip();
        String readOnly = StudioResearch.guidance(shelf, true, false);
        assertTrue(readOnly.contains("历史稿"));
        assertTrue(readOnly.contains("第 7 步仍未核验"));
        assertFalse(readOnly.contains("处理当前任务"));
        var collision = attempt.finish(attempt.pending().id(), new StepReport("version", "已撞题",
                StepReport.Meaning.COLLISION, "已撞题", List.of(), List.of(new StepReport.Receipt(
                StepReport.Check.OVERLAP, "version", "review", "Section 3"))));
        assertTrue(StudioResearch.guidance(collision.stop(), false, true).contains("A 或 C"));
        assertTrue(StudioResearch.guidance(collision.derive(), false, true).contains("重新查重"));
        String closed = StudioResearch.guidance(collision.abandon(), true, false);
        assertTrue(closed.contains("已终止"));
        assertFalse(closed.contains("处理当前任务"));
    }

    @Test void lastInterruptedAttemptMustClearItsBlockBeforeThePlayerCanGrantOneMoreGroup() {
        var sent = ResearchRun.start("p", 4, 1).dispatch("version", "rules");
        var blocked = sent.interrupted(sent.pending().id(), "断线");
        assertTrue(StudioResearch.guidance(blocked, false, true).contains("已达上限"));
        var limit = StudioReview.apply(blocked, StudioReview.template(blocked).replaceFirst("选择=", "选择=重试本轮"));
        assertEquals(ResearchRun.Status.LIMIT, limit.status());
        var ready = StudioReview.apply(limit, StudioReview.template(limit).replaceFirst("选择=", "选择=续组"));
        assertTrue(StudioResearch.guidance(ready, false, true).contains("未发送"));
        assertEquals(2, ready.group());
        assertEquals(0, ready.used());
        assertNull(ready.pending());
    }

    @Test void pausedUnconfirmedRequestRetainsItsReservationAcrossRestartAndResume() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.start(notebook.topics().add("Tree", "Which path?").id(), "stable").id();
        var sent = notebook.run(id).orElseThrow().dispatch("version", "rules");
        var unknown = sent.uncertain(sent.pending().id());
        notebook.saveRun(id, unknown);
        try (var s = new ResearchSession(home, profile, false)) {
            for (var action : List.of("library", "book_0", "research_record", "pause")) {
                s.execute("press", JSON.createObjectNode().put("id", action));
            }
            assertEquals("RESEARCH", s.state().path("screen").textValue());
            assertEquals(unknown.pause(), notebook.run(id).orElseThrow());
            assertTrue(StudioResearch.guidance(s.run, false, true).contains("不会重发"));
            assertTrue(StudioResearch.notice(s.run).contains("第 1 轮已预留"));
        }
        try (var s = new ResearchSession(home, profile, false)) {
            for (var action : List.of("library", "book_0", "research_record", "resume")) {
                s.execute("press", JSON.createObjectNode().put("id", action));
            }
            assertEquals(unknown.pause().resume(), notebook.run(id).orElseThrow());
            assertEquals(0, s.run.used());
            assertEquals(unknown.pending(), s.run.pending());
            assertEquals("UNKNOWN", s.state().path("status").textValue());
            var control = s.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals("reconcile")).findFirst().orElseThrow();
            assertTrue(control.path("nativeOnly").asBoolean());
            assertThrows(IllegalArgumentException.class, () ->
                    s.execute("press", JSON.createObjectNode().put("id", "reconcile")));
            assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", JSON.createObjectNode()
                    .put("x", control.get("x").intValue()).put("y", control.get("y").intValue())));
            assertEquals(unknown.pause().resume(), notebook.run(id).orElseThrow());
            assertFalse(s.state().path("busy").asBoolean());
        }
    }

    @Test void decisionBannerSeparatesCurrentGapsFromEarlierSkippedStepsWithoutQuotingNotes() {
        var sent = ResearchRun.start("p", 4, 1).dispatch("private revision", "private rules");
        var fifth = LegacySkip.skip(sent.finish(sent.pending().id(), StepReport.unverified("private revision", "private")));
        var attempt = fifth.dispatch("private revision", "private rules");
        var blocked = attempt.reject(attempt.pending().id(), "private note");
        assertEquals("本步待核 1 项   ·   跳过第 4 步，仍未核验", StudioResearch.notice(blocked));
        assertTrue(StudioResearch.guidance(blocked.stop(), false, true).contains("阻碍"));
        assertTrue(StudioResearch.guidance(sent, false, true).contains("预留"));
        assertTrue(StudioResearch.guidance(ResearchRun.start("p", 4), false, true).contains("本机"));
        assertTrue(StudioResearch.guidance(ResearchRun.start("p", 4), false, true).contains("官方核验"));
        var last = ResearchRun.start("p", 7, 1).dispatch("version", "rules");
        var shelf = last.finish(last.pending().id(), StepReport.unverified("version", "private")).skip();
        assertTrue(StudioResearch.guidance(shelf, false, false).contains("官方核验未执行"));
    }

    @Test void paperChannelFitsBetweenEditionAndTitleWithoutUsingTheNewPaperDefault() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.paper = paper();
            s.kind = Notebook.Kind.NOTES;
            s.run = ResearchRun.start("p", 1);
            s.edition = 1;
            assertChannel(s, "本篇通道待核对");
            s.activePaperMode = StudioExecution.Mode.DIRECT;
            assertChannel(s, "本篇通道  ·  直连");
            s.edition = 2;
            s.activePaperMode = StudioExecution.Mode.CODEX;
            assertChannel(s, "本篇通道  ·  Codex");
        }
    }

    private static void openResearchRecord(ResearchSession s) {
        for (var action : List.of("library", "book_0", "research_record")) {
            assertTrue(s.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean(), action);
        }
    }

    @Test void previousDirectPaperKeepsItsHistoryAndOffersResearchWithoutChangingRoutes() throws Exception {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var topic = notebook.topics().add("Tree", "Which path?");
        var id = notebook.startReviewed(topic, "", 3, Notebook.Harness.DIRECT).id();
        notebook.saveDraft(id, "Tree", "Let T be a finite tree.");
        var original = notebook.run(id).orElseThrow();
        try (var s = new ResearchSession(home, profile, false)) {
            openResearchRecord(s);
            assertEquals(StudioExecution.Mode.DIRECT, s.activePaperMode);
            assertTrue(StudioResearch.canStart(s, false));
            assertFalse(s.state().path("busy").asBoolean());
            assertChannel(s, "本篇通道  ·  直连");
            assertEquals(Set.of("timeline", "step_rules", "proof_status", "assistants", "submissions",
                    "record_submission", "prepare_submission", "help_submit", "preprint_open",
                    "pause", "target_rate", "pin_lean", "auto_start"), paint(new StudioCanvas(), s));
            s.execute("press", JSON.createObjectNode().put("id", "timeline"));
            while (!s.progress.isEmpty()) {
                s.tick();
                Thread.sleep(5);
            }
            assertEquals(ResearchSession.Screen.REPORT, s.screen);
            assertEquals("研究历程", s.reportTitle);
        }
        assertEquals(original, notebook.run(id).orElseThrow());
        assertEquals(Notebook.Harness.DIRECT, notebook.harness(id).orElseThrow());
        new StudioExecution(profile).saveAll(StudioExecution.Mode.CODEX);
        try (var s = new ResearchSession(home, profile, false)) {
            openResearchRecord(s);
            assertChannel(s, "本篇通道  ·  直连");
            assertTrue(StudioResearch.canStart(s, false));
            assertTrue(paint(new StudioCanvas(), s).contains("auto_start"));
        }
    }

    @Test void previousDirectPaperCanResolveAHeldReceiptWithoutRestartingResearch() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var topic = notebook.topics().add("Tree", "Which path?");
        var id = notebook.startReviewed(topic, "", 3, Notebook.Harness.DIRECT).id();
        var sent = notebook.run(id).orElseThrow().dispatch("version", "rules");
        notebook.saveRun(id, sent.uncertain(sent.pending().id()).pause());
        try (var s = new ResearchSession(home, profile, false)) {
            openResearchRecord(s);
            s.execute("press", JSON.createObjectNode().put("id", "resume"));
            assertEquals(sent.pending(), s.run.pending());
            assertEquals(ResearchRun.Status.UNKNOWN, s.run.status());
            for (var button : List.of("reconcile", "manual_review")) {
                var control = s.state().path("controls").valueStream()
                        .filter(c -> button.equals(c.path("id").asText())).findFirst().orElseThrow();
                assertTrue(control.path("nativeOnly").asBoolean());
                String choice = button.equals("reconcile") ? "确认结果丢失" : "重试本轮";
                s.editor = (title, initial, accept) -> accept.accept(initial.replaceFirst("选择=", "选择=" + choice));
                assertTrue(s.input("ui_click", JSON.createObjectNode().put("x", control.path("x").asInt())
                        .put("y", control.path("y").asInt())).path("ok").asBoolean());
            }
            assertEquals(ResearchRun.Status.READY, s.run.status());
            assertEquals(1, s.run.used());
            assertNull(s.run.pending());
            assertTrue(StudioResearch.canStart(s, false));
            assertTrue(paint(new StudioCanvas(), s).contains("auto_start"));
            assertFalse(s.state().path("busy").asBoolean());
            assertEquals(s.run, notebook.run(id).orElseThrow());
        }
    }

    @ParameterizedTest @EnumSource(StudioExecution.Mode.class)
    void resumeOffersTheExistingRunWithoutAllowingASecondStart(StudioExecution.Mode mode) throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.paper = paper();
            s.kind = Notebook.Kind.NOTES;
            s.edition = 2;
            s.activePaperMode = mode;
            var ready = ResearchRun.start("p", 1);
            var canvas = new StudioCanvas();
            for (var run : List.of(ready.pause(), ready.stop(), ready.dispatch("v1", "rules").stop())) {
                s.run = run;
                for (boolean active : List.of(false, true)) {
                    var actions = paint(canvas, () -> StudioResearch.paint(canvas, s, active, ""));
                    assertTrue(actions.contains("resume"));
                    assertFalse(actions.contains("auto_start"));
                    assertFalse(actions.contains("reconcile"));
                    assertSame(run, s.run);
                }
            }
        }
    }

    @ParameterizedTest @NullSource @EnumSource(Notebook.Harness.class)
    void archivedChannelIsReadFromThePaperWithoutBindingAnOlderArchive(Notebook.Harness harness) throws IOException {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Paths", "How many endpoints?");
        String id = Notebook.paperId(card);
        String state = "research/workflow/state.json";
        if (harness == null) {
            // A pre-channel archive never had a binding, including in its first committed checkpoint.
            book.store().create(id, card.title());
            var old = JSON.createObjectNode().put("id", id).put("imported", false)
                    .putPOJO("origin", card).putPOJO("run", ResearchRun.start(id, 1, 1));
            book.store().saveEvidence(id, state, JSON.writeValueAsBytes(old));
            book.topics().markStarted(card.id(), id);
        } else {
            book.startReviewed(card, "", 1, harness);
        }
        var paper = book.store().saveDraft(id, "A nontrivial path has two endpoints.", null);
        var run = book.run(id).orElseThrow();
        for (int step = 1; step <= 7; step++) {
            var sent = run.dispatch("v1", "rules");
            run = LegacySkip.skip(sent.finish(sent.pending().id(), StepReport.unverified("v1", "No evidence.")));
        }
        book.saveRun(id, run);
        assertEquals(Notebook.Kind.COMPLETED, book.kind(id));
        var checkpoint = paper.directory().resolve(state);
        var before = Files.readAllBytes(checkpoint);
        var modified = Files.getLastModifiedTime(checkpoint);
        var head = paper.directory().resolve(".git/refs/heads/master");
        String commit = Files.readString(head);
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH,
                harness == Notebook.Harness.CODEX ? StudioExecution.Mode.DIRECT : StudioExecution.Mode.CODEX);

        try (var s = new ResearchSession(home, profile, false)) {
            for (String idButton : List.of("library", "book_0", "paper_tools", "research_record")) {
                assertTrue(s.execute("press", JSON.createObjectNode().put("id", idButton)).path("ok").asBoolean());
                if (idButton.equals("book_0")) assertEquals(ResearchSession.Screen.READER, s.screen);
            }
            assertEquals(ResearchSession.Screen.RESEARCH, s.screen);
            assertEquals(Notebook.Kind.COMPLETED, s.kind);
            assertEquals(run, s.run);
            assertFalse(StudioResearch.canStart(s, false));
            assertChannel(s, switch (harness) {
                case DIRECT -> "本篇通道  ·  直连";
                case CODEX -> "本篇通道  ·  Codex";
                case null -> "本篇通道待核对";
            });
        }
        assertEquals(commit, Files.readString(head));
        assertEquals(modified, Files.getLastModifiedTime(checkpoint));
        assertArrayEquals(before, Files.readAllBytes(checkpoint));
        assertEquals(Optional.ofNullable(harness), new Notebook(home, profile).harness(id));
    }

    private static void assertChannel(ResearchSession s, String label) throws IOException {
        var actual = new StudioCanvas();
        assertTrue(paint(actual, s).contains("assistants"));
        var expected = new StudioCanvas();
        paint(expected, () -> expected.text(label, 256, 165, 17, new Color(0x143e37)));
        // Reserve the space left of the model button, below the version, above even a two-line paper title.
        assertArrayEquals(expected.frame.getRGB(236, 148, 243, 27, null, 0, 243),
                actual.frame.getRGB(236, 148, 243, 27, null, 0, 243));
    }

    @Test void fullWidthTitleAndLargeCountersStayInsideTheRecordPanel() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = paper();
            s.kind = Notebook.Kind.NOTES;
            s.edition = 2;
            s.run = new ResearchRun("p", Integer.MAX_VALUE, 4, Integer.MAX_VALUE, Integer.MAX_VALUE,
                    ResearchRun.Status.LIMIT, ResearchRun.Hold.NONE, null, List.of(), List.of());
            assertTrue(paint(canvas, s).contains("manual_review"));
            assertEquals("第2147483647组　已计 2147483647/2147483647 轮", StudioResearch.attempts(s.run));
            for (int y = 100; y <= 720; y++) {
                for (int x = 856; x < canvas.frame.getWidth(); x++) {
                    if (canvas.frame.getRGB(x, y) != 0) fail("研究记录越界 " + x + ", " + y);
                }
            }
        }
    }

    private Paper paper() {
        var first = new Version(1, home.resolve("one.tex"), Optional.empty());
        var second = new Version(2, home.resolve("two.tex"), Optional.empty());
        return new Paper("p", "长题名".repeat(150), home, List.of(first, second));
    }

    private static Set<String> paint(StudioCanvas canvas, ResearchSession s) {
        return paint(canvas, () -> StudioResearch.paint(canvas, s));
    }

    private static Set<String> paint(StudioCanvas canvas, Runnable render) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            render.run();
        } finally {
            canvas.g.dispose();
        }
        var ids = new HashSet<String>();
        var boxes = new ArrayList<Rectangle>();
        for (var button : canvas.controls) {
            assertTrue(ids.add(button.id()));
            assertEquals(LOCAL.contains(button.id()), button.nativeOnly(), button.id());
            var box = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(new Rectangle(58, 115, 807, 598).contains(box));
            assertTrue(boxes.stream().noneMatch(box::intersects));
            boxes.add(box);
            assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        }
        return ids;
    }
}
