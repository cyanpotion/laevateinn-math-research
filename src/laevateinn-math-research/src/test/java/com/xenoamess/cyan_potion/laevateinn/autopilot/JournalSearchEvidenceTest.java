package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class JournalSearchEvidenceTest {
    private static final Path HOME = Path.of(".");
    private static final String PAGE = "https://synthetic.invalid/evidence";
    @TempDir Path profile;
    private Stage.Context context;

    @BeforeEach void setup() throws IOException {
        var book = new Notebook(HOME, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add("Finite trees", "Is a path unique?").id(), "stable").id();
        book.store().saveDraft(id, "A path in a tree.", null);
        String revision = Stage.revisionOf(book, id);
        var run = book.run(id).orElseThrow().dispatch(revision, "opening");
        var receipts = StepReport.required(1).stream()
                .map(check -> new StepReport.Receipt(check, revision, "fixture", "synthetic")).toList();
        var opened = run.finish(run.pending().id(), new StepReport(revision, "初稿完成", StepReport.Meaning.COMPLETE,
                "初稿完成", List.of(), receipts));
        String digest = new RuleLoader(HOME.resolve("math_research_public")).snapshot(2, RuleLoader.Role.COORDINATOR).digest();
        context = new Stage.Context(book, HOME, profile, book.saveRun(id, opened.dispatch(revision, digest)), 1, 70, revision);
    }

    private Stage.Evidence apply(ObjectNode data, String... pages) throws IOException {
        var answer = new Stage.Answer(data, "survey", true, Instant.now(), Instant.now(), false,
                StepReport.Meaning.COMPLETE, List.of(pages));
        return new JournalStage().apply(context, answer, null);
    }

    private String report() throws IOException {
        return new String(context.notebook().store().readCommittedEvidence(
                context.id(), JournalSearchReport.FILE, 1 << 20).orElseThrow(), UTF_8);
    }

    @Test void aPrivatePageCannotServeAsEvidenceEvenWhenOtherFieldsMatch() throws IOException {
        var data = JournalStageTest.sample();
        var row = (ObjectNode) data.at("/routes/1");
        row.put("费用来源", row.get("费用来源").asText().replace(PAGE, "https://localhost/private"));
        var result = apply(data, PAGE);
        assertTrue(result.receipts().isEmpty());
        String gap = String.join(" ", result.gaps());
        assertTrue(gap.contains("第 2 条") && gap.contains("费用来源") && gap.contains("公开网址"), gap);
        assertFalse(gap.contains("localhost"));
        assertTrue(context.notebook().store().readEvidence(context.id(), JournalStage.FILE).isEmpty());
        assertTrue(context.notebook().store().readEvidence(context.id(), JournalSearchReport.FILE).isEmpty());
        assertTrue(new VenueAutomation(context.notebook(), context.id(), 1, HOME, profile).registered().isEmpty());
    }

    @Test void unresolvedFindingsStayVisibleWithAndWithoutReturnedPages() throws IOException {
        var data = JournalStageTest.sample();
        ((ObjectNode) data.at("/routes/0")).put("AI研究", "未知").put("名额", "未知")
                .put("冷却适用", "未知").put("触发条件", "未查明").put("本稿录用区间", "无法估计");
        ((ObjectNode) data.at("/routes/2")).put("费用", "未知");
        for (String[] pages : List.of(new String[]{PAGE}, new String[0])) {
            assertTrue(apply(data, pages).gaps().isEmpty());
            String report = report();
            assertTrue(report.contains(pages.length == 0 ? "另有 33 栏需补核" : "其中 33 栏的网址在清单中"));
            assertTrue(report.contains("第 1 条 · Example 1 · regular，仍未查明的项目有AI研究、名额、冷却适用、触发条件"));
            assertTrue(report.contains("第 1 条 · Example 1 · regular，本稿录用概率无法估计"));
            assertTrue(report.contains("第 3 条 · Example 3 · regular，仍未查明的项目有费用"));
            assertFalse(report.contains("合成检索依据"));
            assertEquals(-1, JournalStage.firstChoice(context).low());
        }
    }

    @Test void conflictingRankingsAreFlaggedOnlyForTheSameJournalAndScope() throws IOException {
        var data = JournalStageTest.sample();
        var base = (ObjectNode) data.at("/routes/0");
        var alternate = base.deepCopy().put("期刊", "Alias").put("别名", "Example 1")
                .put("路线", "open").put("分区", "二区");
        String other = "https://synthetic.invalid/other";
        alternate.put("分区来源", base.get("分区来源").asText().replace(PAGE, other));
        data.withArray("routes").add(alternate);
        assertTrue(apply(data, PAGE, other).gaps().isEmpty());
        assertTrue(report().contains("第 1 条与第 4 条的同刊分区记录不一致"));
        assertEquals("三区", JournalStage.firstChoice(context).division());
        alternate.put("分区版本", "另一版");
        assertTrue(apply(data, PAGE, other).gaps().isEmpty());
        assertFalse(report().contains("分区记录不一致"));
    }
}
