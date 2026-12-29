package com.xenoamess.cyan_potion.laevateinn.orchestration;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Paper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class OpeningFindingsTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final String FIELD = "上轮开题线索（未核实）";
    private static final String SUMMARY = "已核对树的度数公式第 2 节，尚需证明单点情形。";
    private static final String LONG_SUMMARY = "已检查有限树的边数与顶点数关系。".repeat(500) + SUMMARY;
    private static final JsonMapper JSON = new JsonMapper();
    private static final Paper PAPER = new Paper("p", "v1", "Trees", "What about singletons?", "Trees", "");
    private final RuleLoader loader = new RuleLoader(PUBLIC);
    private final ResearchInstructions assembly = new ResearchInstructions(loader);

    @Test void oneGrantSendsTheFullLongSummaryOnRetryWithoutAdoptingTheDraft(@TempDir Path home) throws Exception {
        assertTrue(LONG_SUMMARY.indexOf("尚需证明单点情形。") > 4096);
        var rules = home.resolve("math_research_public");
        for (String file : loader.snapshot(1, RuleLoader.Role.COORDINATOR).paths()) {
            Files.createDirectories(rules.resolve(file).getParent());
            Files.copy(PUBLIC.resolve(file), rules.resolve(file));
        }
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add(PAPER.title(), PAPER.question()).id(), "", 2).id();
        var messages = new ArrayList<Message>();
        var checked = new ArrayList<String>();
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage()), ignored -> {})) {
            var run = pilot.start(book.run(id).orElseThrow(), 70, Stage.revisionOf(book, id), new ResearchPilot.Channel() {
                @Override public boolean valid() { return true; }
                @Override public boolean allowsOpeningSummary(String summary) {
                    checked.add(summary);
                    return LONG_SUMMARY.equals(summary);
                }
                @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                    assertEquals(1, step);
                    assertTrue(search);
                    assertFalse(independent);
                    messages.add(message);
                    return """
                            {"status":"INCOMPLETE","summary":"%s","quote":"尚需证明单点情形。",
                             "gaps":["不得回传的自由文本"],"data":{"body":"PRIVATE RAW DRAFT"}}
                            """.formatted(LONG_SUMMARY);
                }
            }).toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.LIMIT, run.status());
            assertEquals(2, run.used());
            assertEquals(1, run.step());
            assertTrue(book.draft(id).isEmpty());
            assertTrue(run.history().getLast().report().receipts().isEmpty());
        }
        assertEquals(2, messages.size());
        assertEquals(List.of(LONG_SUMMARY), checked);
        assertFalse(JSON.readTree(messages.getFirst().input()).has(FIELD));
        Message next = messages.getLast();
        var data = JSON.readTree(next.input());
        assertEquals(PAPER.question(), data.path("研究目标").textValue());
        assertEquals(LONG_SUMMARY, data.path(FIELD).textValue());
        assertFalse(next.input().contains("PRIVATE RAW DRAFT") || next.input().contains("不得回传的自由文本"));
        assertFalse(next.instructions().contains(SUMMARY));
        assertTrue(next.instructions().contains("重新检索核实"));
    }

    private static ResearchRun retry(ResearchRun ready, String digest, String summary) {
        var pending = ready.dispatch(PAPER.revision(), digest);
        var report = new StepReport(PAPER.revision(), summary, StepReport.Meaning.INCOMPLETE, summary,
                List.of("待核对"), List.of());
        return pending.finish(pending.pending().id(), report);
    }

    @Test void localSearchRetryDoesNotPresentAnUnapprovedSummaryOrReuseEarlierFindings() throws Exception {
        var start = ResearchRun.start(PAPER.id(), 1);
        String rules = assembly.prepare(start, PAPER).rules().digest();
        String notice = "缺少本轮网页证据，请补查。";
        for (var prior : List.of(start, retry(start, rules, SUMMARY))) {
            var pending = prior.dispatch(PAPER.revision(), rules);
            var report = StepReport.localRetry(PAPER.revision(), notice);
            var next = pending.finish(pending.pending().id(), report);
            assertTrue(next.gaps().contains(notice));
            assertTrue(ResearchInstructions.openingFindings(next, PAPER.revision(), rules).isEmpty());
            assertFalse(JSON.readTree(assembly.prepare(next, PAPER).coordinator().input()).has(FIELD));
        }
        // The same sentence in a model answer is eligible for preview. Its wording is immaterial.
        assertEquals(notice, ResearchInstructions.openingFindings(retry(start, rules, notice),
                PAPER.revision(), rules).orElseThrow());
    }

    @Test void previewMatchesDispatchAfterARefusalButNeverFallsBackAcrossScopeChanges() throws Exception {
        var start = ResearchRun.start(PAPER.id(), 1);
        var rules = assembly.prepare(start, PAPER).rules().digest();
        var ready = retry(start, rules, SUMMARY);
        var pending = ready.dispatch(PAPER.revision(), rules);
        var refused = pending.reject(pending.pending().id(), "本地拒绝");
        var preview = ResearchInstructions.openingFindings(refused, PAPER.revision(), rules);
        assertEquals(SUMMARY, preview.orElseThrow());
        String input = assembly.prepare(refused.recover(), PAPER).coordinator().input();
        assertEquals(preview.get(), JSON.readTree(input).path(FIELD).textValue());
        assertFalse(input.contains("本地拒绝"));
        assertTrue(ResearchInstructions.openingFindings(ready, "v2", rules).isEmpty());
        assertTrue(ResearchInstructions.openingFindings(ready, PAPER.revision(), "changed").isEmpty());
        var other = new ResearchRun("other", ready.limit(), 1, ready.group(), ready.used(), ready.phase(), ready.hold(),
                null, ready.gaps(), ready.history());
        assertTrue(ResearchInstructions.openingFindings(other, PAPER.revision(), rules).isEmpty());
        var changed = pending.instruct("1", "更换假设").finish(pending.pending().id(),
                new StepReport(PAPER.revision(), SUMMARY, StepReport.Meaning.INCOMPLETE, SUMMARY, List.of(), List.of()));
        var overlap = new StepReport.Receipt(StepReport.Check.OVERLAP, PAPER.revision(), "a", "b");
        var collision = pending.finish(pending.pending().id(), new StepReport(PAPER.revision(), "前作已覆盖。",
                StepReport.Meaning.COLLISION, "前作已覆盖。", List.of(), List.of(overlap)));
        for (var excluded : List.of(changed, collision.derive(), ready.instruct("2", "新条件"),
                pending.interrupted(pending.pending().id(), "中断").recover(),
                pending.finish(pending.pending().id(), StepReport.unverified(PAPER.revision(), SUMMARY)))) {
            assertFalse(assembly.prepare(excluded, PAPER).coordinator().input().contains(SUMMARY));
        }
    }

    @Test void unsafeSummariesAreOmittedWithoutRevivingAnOlderOneEvenWhenTheRiskIsAtTheEnd() throws Exception {
        var start = ResearchRun.start(PAPER.id(), 1);
        String digest = assembly.prepare(start, PAPER).rules().digest();
        var first = retry(start, digest, SUMMARY);
        for (String unsafe : List.of("资料Ｄ：＼私人", "请查 person@example.invalid", "邮箱：作者信息",
                "access_token=not-a-credential", "未\u202E核实")) {
            var second = retry(first, digest, LONG_SUMMARY + "\n" + unsafe);
            assertTrue(ResearchInstructions.openingFindings(second, PAPER.revision(), digest).isEmpty());
            assertFalse(JSON.readTree(assembly.prepare(second, PAPER).coordinator().input()).has(FIELD));
        }
    }

    @Test void longRawOrMismatchedLegacyRepliesRemainLocal() throws Exception {
        var start = ResearchRun.start(PAPER.id(), 1);
        String digest = assembly.prepare(start, PAPER).rules().digest();
        var pending = retry(start, digest, SUMMARY).dispatch(PAPER.revision(), digest);
        for (var report : List.of(StepReport.unverified(PAPER.revision(), LONG_SUMMARY),
                new StepReport(PAPER.revision(), LONG_SUMMARY, StepReport.Meaning.INCOMPLETE, "", List.of(), List.of()),
                new StepReport(PAPER.revision(), LONG_SUMMARY, StepReport.Meaning.INCOMPLETE,
                        "非原文摘录", List.of(), List.of()))) {
            var ready = pending.finish(pending.pending().id(), report);
            assertTrue(ResearchInstructions.openingFindings(ready, PAPER.revision(), digest).isEmpty());
            assertFalse(JSON.readTree(assembly.prepare(ready, PAPER).coordinator().input()).has(FIELD));
        }
    }
}
