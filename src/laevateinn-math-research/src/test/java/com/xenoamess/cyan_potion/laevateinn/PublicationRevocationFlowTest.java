package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Two real local editions and a revised decision. All journal entries are synthetic and stay offline. */
final class PublicationRevocationFlowTest {
    @TempDir Path home;

    private Path profile() { return home.resolve("profile"); }

    private void log(String id, String action, String... values) throws IOException {
        String form = StudioSubmissions.template(profile(), id).replace("\n事件=", "\n事件=" + action);
        for (String value : values) {
            String key = "\n" + value.substring(0, value.indexOf('=') + 1);
            int start = form.indexOf(key);
            assertTrue(start >= 0);
            form = form.substring(0, start) + "\n" + value + form.substring(form.indexOf('\n', start + 1));
        }
        String result = StudioSubmissions.record(profile(), id, form);
        assertTrue(result.startsWith("已在本机登记"), result);
    }

    private record View(int[] shelf, int[] journal) { }

    private View reopen(String id, boolean accepted) throws IOException {
        try (var session = new ResearchSession(home, profile(), false)) {
            session.execute("press", JsonNodeFactory.instance.objectNode().put("id", "career"));
            assertEquals(ResearchSession.Screen.CAREER, session.screen);
            var image = session.render();
            var career = new Career(profile()).refresh(session.notebook);
            assertEquals(1.0, career.affection());
            assertEquals(1, career.completed());
            assertEquals(accepted ? Set.of(id) : Set.of(), career.accepted());
            assertEquals(Set.of(id), career.published());
            assertEquals(Set.of(id), career.zoneOne());
            return new View(image.getRGB(100, 210, 530, 72, null, 0, 530),
                    image.getRGB(87, 641, 745, 30, null, 0, 745));
        }
    }

    @Test void retractingAndRestoringTheRevisionDecisionLeavesTheArticleAndSingleShelfCreditIntact()
            throws IOException {
        var room = new Notebook(home, profile());
        String id = room.start(room.topics().add("树", "How many leaves?").id(), "stable", 10).id();
        room.saveDraft(id, 0, "Leaves", "Every finite tree with at least two vertices has two leaves.");
        log(id, "投稿", "期刊=Example Journal", "版本=1");
        log(id, "小修");
        room.saveDraft(id, 1, "Leaves", "Every finite tree with at least two vertices has at least two leaves.");
        log(id, "修回", "版本=2");
        var run = room.run(id).orElseThrow();
        for (int step = 1; step <= 7; step++) {
            for (int i = 0; i < run.limit(); i++) {
                run = run.dispatch("v2", "test");
                run = run.finish(run.pending().id(), StepReport.unverified("v2", "Missing evidence"));
            }
            run = LegacySkip.skip(run);
        }
        room.saveRun(id, run);
        log(id, "录用", "依据=second edition letter", "已核对=是");
        log(id, "发表", "时间=2025-08-01T12:00Z", "依据=journal issue", "已核对=是",
                "文章页=https://example.invalid/leaves", "年份=2025", "分区体系=Test", "学科=Math",
                "分区=1", "分区依据=yearly chart", "分区已核对=是");
        View original = reopen(id, true);
        log(id, "录用", "更正序号=1.4", "原因=录用信版本待核");
        View pending = reopen(id, false);
        assertArrayEquals(original.shelf(), pending.shelf());
        assertFalse(Arrays.equals(original.journal(), pending.journal()));

        log(id, "录用", "更正序号=1.4", "原因=重新核对第二版", "依据=corrected letter", "已核对=是");
        View restored = reopen(id, true);
        assertArrayEquals(original.shelf(), restored.shelf());
        assertArrayEquals(original.journal(), restored.journal());
        var timeline = new SubmissionLedger(profile()).timelines().getFirst();
        assertEquals(1, timeline.events().getFirst().delivery().edition());
        assertEquals(2, timeline.delivery().edition());
        assertEquals(1, timeline.resubmissions());
        assertEquals(5, timeline.events().size());
        assertEquals(7, timeline.history().size());
    }
}
