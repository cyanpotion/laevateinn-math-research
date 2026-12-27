package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class JournalSensitiveFieldTest {
    private record Problem(int row, String key, String value, String category) {
        ObjectNode proposal() {
            var data = JournalStageTest.sample();
            var route = (ObjectNode) data.path("routes").get(row - 1);
            if (JournalStage.SOURCES.contains(key)) {
                var pieces = route.path(key).textValue().split("\\|", -1);
                pieces[1] = " " + value + " ";
                route.put(key, String.join("|", pieces));
            } else {
                route.put(key, value);
            }
            return data;
        }

        String message() { return "第 " + row + " 条的" + key + "含" + category + "。"; }
        @Override public String toString() { return category; }
    }

    private static List<Problem> problems() {
        return List.of(new Problem(1, "理由", "PRIVATE_NOTE\n", "控制字符"),
                new Problem(3, "AI署名来源", "PRIVATE_CONTACT＠example.org", "身份或联系信息"),
                new Problem(2, "别名", "C:\\Users\\PRIVATE_OWNER\\journal", "私人路径"),
                new Problem(3, "费用来源", "API_KEY:PRIVATE_MARKER", "凭据标记"));
    }

    @ParameterizedTest @MethodSource("problems")
    void onlyTheRowAndAllowedFieldIdentifyTheProblem(Problem problem) {
        var data = problem.proposal();
        var error = assertThrows(IOException.class, () -> JournalStage.routes(data, LocalDate.now()));
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains("PRIVATE_"));
        assertEquals(problem.message(), error.getMessage());
        assertTrue(JournalStage.isFieldWarning(error.getMessage()));
        assertFalse(JournalStage.isFieldWarning(error.getMessage() + problem.value()));
    }

    @Test void aModelSuppliedFieldNameCanNeverBecomeTheDiagnostic() {
        var data = JournalStageTest.sample();
        ((ObjectNode) data.at("/routes/1")).put("PRIVATE_KEY＠example.org", "PRIVATE_VALUE\n");
        var error = assertThrows(IOException.class, () -> JournalStage.routes(data, LocalDate.now()));
        assertFalse(error.getMessage().isBlank());
        assertFalse(error.getMessage().contains("PRIVATE_"));
        assertFalse(error.getMessage().contains("example.org"));
        assertNull(error.getCause());
        assertFalse(JournalStage.isFieldWarning(error.getMessage()));
        assertFalse(JournalStage.isFieldWarning("第 2 条的PRIVATE_KEY含控制字符。"));
    }

    @Test void archivedRowsStillUseTheHistoricalTrimmingRule() throws IOException {
        var data = JournalStageTest.sample();
        ((ObjectNode) data.at("/routes/2")).put("理由", "旧版核查说明\n");
        assertEquals("旧版核查说明", JournalStage.routes(data, null).get(2).get("理由"));
        var error = assertThrows(IOException.class, () -> JournalStage.routes(data, LocalDate.now()));
        assertEquals("第 3 条的理由含控制字符。", error.getMessage());
    }

    @Test void oneUnsafeFieldCannotReserveAJournalOrEarnAReceipt(@TempDir Path profile) throws IOException {
        Path home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var card = book.topics().add("Trees", "Is a tree path unique?");
        var id = book.start(card.id(), "stable", 1).id();
        book.saveDraft(id, "Trees", "Every pair of vertices in a tree has a unique path.");
        var revision = Stage.revisionOf(book, id);
        var rules = book.rules().snapshot(2, RuleLoader.Role.COORDINATOR).digest();
        var pending = book.saveRun(id, ResearchRun.start(id, 2, 1).dispatch(revision, rules));
        var context = new Stage.Context(book, home, profile, pending, 1, 70, revision);
        var stage = new JournalStage();
        for (var problem : problems()) {
            var answer = new Stage.Answer(problem.proposal(), "synthetic-survey", true);
            var evidence = stage.apply(context, answer, null);
            assertTrue(evidence.receipts().isEmpty());
            assertEquals(List.of(problem.message()), evidence.gaps());
            var desk = new VenueAutomation(book, id, 1, home, profile);
            assertTrue(desk.registered().isEmpty());
            assertFalse(desk.hasRecord());
            assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
            assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
            assertTrue(book.store().readEvidence(id,
                    "research/journal/attempt-" + pending.history().size() + "-draft.json").isEmpty());
            assertEquals(pending, book.run(id).orElseThrow());
        }
    }
}
