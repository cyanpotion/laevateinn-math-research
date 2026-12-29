package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class JournalDraftDateTest {
    private static final String PAGE = "https://example.org/terms";
    private static final String CHECKED = "2024-02-29";
    private static final String PREFIX = "第 1 条的费用来源未通过字段检查。";

    private static ObjectNode withFeeSource(String finding, String checked, String through) {
        var data = JournalStageTest.sample();
        ((ObjectNode) data.at("/routes/0")).put("费用来源", String.join(" | ", PAGE, finding, checked, through));
        return data;
    }

    @Test void allThreeTiersCanLackPublishedDeadlinesWithoutInventingDates(@TempDir Path profile) throws IOException {
        var data = JournalStageTest.sample();
        var values = List.of("未注明", "未公布", "");
        for (int i = 0; i < values.size(); i++) {
            var row = (ObjectNode) data.path("routes").get(i);
            for (String key : JournalStage.SOURCES) {
                row.put(key, String.join(" | ", PAGE, "公开条款 " + key, CHECKED, values.get(i)));
            }
        }
        var input = data.deepCopy();
        var cleaned = JournalDraftFields.clean(data);
        assertEquals(input, data);
        assertEquals(cleaned, JournalDraftFields.clean(cleaned));
        for (int i = 0; i < values.size(); i++) {
            var row = cleaned.path("routes").get(i);
            for (String key : JournalStage.SOURCES) {
                assertEquals(String.join(" | ", PAGE, "公开条款 " + key, CHECKED, i == 2 ? "未注明" : values.get(i)),
                        row.path(key).textValue());
            }
        }

        var home = Path.of(".");
        var collection = profile.resolve("collection");
        var book = new Notebook(home, profile, collection);
        var card = book.topics().add("Trees", "Is a path unique?");
        var id = book.start(card.id(), "stable").id();
        book.saveDraft(id, "Trees", "A tree has a unique path between any two vertices.");
        var revision = Stage.revisionOf(book, id);
        var rules = book.rules().snapshot(2, RuleLoader.Role.COORDINATOR).digest();
        var pending = book.saveRun(id, ResearchRun.start(id, 2).dispatch(revision, rules));
        var context = new Stage.Context(book, home, profile, pending, 1, 70, revision);
        var now = Instant.now();
        var answer = new Stage.Answer(data, "survey", true, now, now, false, StepReport.Meaning.INCOMPLETE, List.of(PAGE));
        var evidence = new JournalStage().apply(context, answer, null);
        assertTrue(evidence.receipts().isEmpty());
        var report = new StepReport(revision, "待核查", StepReport.Meaning.INCOMPLETE, "待核查",
                evidence.gaps(), evidence.receipts(), evidence.gaps().size());
        book.saveRun(id, pending.finish(pending.pending().id(), report));
        var reopened = new Notebook(home, profile, collection);
        var run = reopened.run(id).orElseThrow();
        var draft = JournalDraft.read(reopened, run, JournalDraft.latestIndex(run)).orElseThrow().report();
        assertEquals(33, draft.lines().filter(line -> line.endsWith(" | 未注明") || line.endsWith(" | 未公布")).count());
        assertTrue(reopened.store().readEvidence(id, JournalStage.FILE).isEmpty());
    }

    @Test void checkedDayStaysMandatoryAndAnExplicitExpiryKeepsItsOriginalOrder() throws IOException {
        var sameDay = withFeeSource("费用表", CHECKED, CHECKED);
        assertEquals(sameDay, JournalDraftFields.clean(sameDay));
        for (String day : List.of("", "未注明", "未公布", "2024-02-30")) {
            var data = withFeeSource("费用表", day, "未注明");
            assertTrue(assertThrows(IOException.class, () -> JournalDraftFields.clean(data))
                    .getMessage().startsWith(PREFIX + "第三栏核查日"));
        }
        var earlier = withFeeSource("费用表", CHECKED, "2024-02-28");
        assertTrue(assertThrows(IOException.class, () -> JournalDraftFields.clean(earlier))
                .getMessage().startsWith(PREFIX + "第四栏有效至不能早于"));
    }

    @Test void onlyExactOldAndNewExpiryHelpMayAppearInReceipts() {
        String old = PREFIX + "第四栏有效至请按 YYYY-MM-DD 填写真实日期。";
        assertTrue(JournalDraftFields.isDiagnostic(old));
        assertFalse(JournalDraftFields.isDiagnostic(old + "private"));
        for (String invalid : List.of("未知", "永久", "未注明 private", "2024-02-30", "2024-3-01", "+10000-01-01")) {
            var data = withFeeSource("费用表", CHECKED, invalid);
            var failure = assertThrows(IOException.class, () -> JournalDraftFields.clean(data));
            assertNull(failure.getCause());
            String message = failure.getMessage();
            assertTrue(message.startsWith(PREFIX + "第四栏有效至请按"));
            assertTrue(message.contains("未注明"));
            assertFalse(message.contains(invalid));
            assertTrue(JournalDraftFields.isDiagnostic(message));
            assertFalse(JournalDraftFields.isDiagnostic(message + "private"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"S2O / 常规均未注明截止日", "Aims / Scope 提及组合数学", "费用表 2025 / 2026 年版",
            "Aims / Scope: findings", "Aims / Scope：条款", "Aims / Scope; fees"})
    void publicSectionLabelsCanUseASpacedSeparatorInFindings(String finding) throws IOException {
        var data = withFeeSource(finding, CHECKED, "未注明");
        assertEquals(data, JournalDraftFields.clean(data));
    }

    @Test void aMissingDeadlineAndPublicHeadingCannotMaskAnotherLocationOrIdentity() {
        for (String text : List.of("A / C:\\Users\\private", "A / https://example.org/private", "A / /Users/private",
                "A /home/private", "A /local", "A /", "A / ~/private", "A / profile/private", "A / ../private",
                "A / memo.md", "A / data:text/plain,secret", "A / secret@example.org", "A / token=private", "A / 作者：private")) {
            var data = withFeeSource("Aims / Scope " + text, CHECKED, "未注明");
            var failure = assertThrows(IOException.class, () -> JournalDraftFields.clean(data));
            assertTrue(JournalDraftFields.isDiagnostic(failure.getMessage()));
            assertFalse(failure.getMessage().contains("private"));
        }
    }
}
