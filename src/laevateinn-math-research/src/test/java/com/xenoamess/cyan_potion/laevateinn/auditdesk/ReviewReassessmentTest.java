package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewReassessmentTest {
    @TempDir Path home;
    private Notebook book;
    private Path profile;
    private String id;

    private static String fill(String card, String reviewer, String note) {
        return card.replace("审稿编号=", "审稿编号=" + reviewer)
                .replace("\n证据基准=", "\n证据基准=articles-A")
                .replace("\n本轮复核=", "\n本轮复核=" + note)
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=3")
                .replaceAll("(?m)^(依据·[^=\\n]+)=$", "$1=" + note)
                .replace("\n无建设性意见=", "\n无建设性意见=是")
                .replace("\n无实质改进空间=", "\n无实质改进空间=是");
    }

    private void start() throws IOException {
        var bundled = Path.of("math_research_public");
        for (String file : new RuleLoader(bundled).snapshot(5, RuleLoader.Role.INDEPENDENT).paths()) {
            var target = home.resolve(bundled).resolve(file);
            Files.createDirectories(target.getParent());
            Files.copy(bundled.resolve(file), target);
        }
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        var topic = book.topics().add("Tree distance", "How long is a path between leaves?");
        id = book.start(topic.id(), "stable").id();
        book.saveDraft(id, "Tree distance", "Consider a tree.");
        saveMain(1, "old", "旧理由第 1 行");
        book.saveDraft(id, "Tree distance", "Consider a finite tree.");
    }

    private void saveMain(int edition, String reviewer, String note) throws IOException {
        String raw = ReviewDesk.template(book, id, edition, home, profile);
        ReviewDesk.save(book, id, edition, home, profile, fill(raw, reviewer, note));
    }

    @Test void blindSheetRejectsBorrowedEvidenceChangedScopeAndStaleBatches() throws IOException {
        start();
        assertFalse(ReviewDesk.canReassess(book, id, 2, home, profile));
        assertThrows(ReviewDesk.Unavailable.class, () -> ReviewDesk.previousTemplate(book, id, 2, home, profile));
        saveMain(2, "now", "新理由第 2 行");
        String raw = ReviewDesk.previousTemplate(book, id, 2, home, profile);
        for (String hidden : List.of("旧理由", "新理由", "articles-A", "审稿编号=old", "审稿编号=now", "数学正确性=3")) {
            assertFalse(raw.contains(hidden));
        }
        String valid = fill(raw, "check", "复查第 3 行边界");
        var history = new ReviewHistory(profile, id);
        var original = history.snapshot();
        for (String invalid : List.of(
                valid.replace("重评第 1 版", "重评第 2 版"),
                valid.replace("审稿编号=check", "审稿编号=now"),
                valid.replace("articles-A", "articles-B"),
                valid.replace("\n基础·研究效率=3", "\n基础·研究效率=不适用"),
                valid.replace("依据·基础·研究效率=复查第 3 行边界", "依据·基础·研究效率=同上"),
                valid.replace("本轮复核=复查第 3 行边界", "本轮复核=尚未复核"),
                fill(raw, "check", "旧理由第 1 行"), fill(raw, "check", "新理由第 2 行"))) {
            assertNotEquals(valid, invalid);
            assertThrows(ReviewDesk.Unavailable.class,
                    () -> ReviewDesk.savePrevious(book, id, 2, home, profile, invalid));
        }
        assertEquals(original, history.snapshot());
        saveMain(2, "next", "同版复核第 4 行");
        assertThrows(ReviewDesk.Unavailable.class, () -> ReviewDesk.savePrevious(book, id, 2, home, profile, valid));
        assertTrue(history.snapshot().reassessments().isEmpty());
    }

    @Test void longReassessmentSurvivesReopenWithoutEnteringTheNextBlindSheetOrDiscussion() throws IOException {
        start();
        saveMain(2, "now", "新稿逐边检验");
        var history = new ReviewHistory(profile, id);
        var before = history.snapshot();
        String excerpt = ReviewDesk.excerpt(book, id, 2, home, profile);
        String raw = ReviewDesk.previousTemplate(book, id, 2, home, profile);
        String note = "逐边复查两端距离。".repeat(8_000) + "末项核实了单点树。";
        String form = fill(raw, "paired-check", "前版独立核对")
                .replace("本轮复核=前版独立核对", "本轮复核=" + note);
        assertTrue(note.length() > 65_536);
        String invalid = form.replace("依据·基础·研究效率=前版独立核对", "依据·基础·研究效率=同上");
        assertNotEquals(form, invalid);
        assertThrows(ReviewDesk.Unavailable.class, () -> ReviewDesk.savePrevious(book, id, 2, home, profile, invalid));
        assertEquals(before, history.snapshot());

        String saved = ReviewDesk.savePrevious(book, id, 2, home, profile, form.replace("\n", "\r\n"));
        var reopened = new Notebook(home, profile);
        var after = new ReviewHistory(profile, id).snapshot();
        assertEquals(before.entries(), after.entries());
        assertEquals(1, after.reassessments().size());
        assertEquals(form, after.reassessments().getFirst().form());
        assertFalse(ReviewDesk.canReassess(reopened, id, 2, home, profile));
        assertEquals(excerpt, ReviewDesk.excerpt(reopened, id, 2, home, profile));
        String report = ReviewDesk.report(reopened, id, 2, home, profile);
        assertTrue(report.contains("手录前版重评"));
        for (String visible : List.of(saved, report, ReviewDesk.template(reopened, id, 2, home, profile))) {
            assertFalse(visible.contains("逐边复查") || visible.contains("末项核实") || visible.contains("paired-check"));
        }
    }

    @Test void changedRulesInvalidateBothEditorsAndAChangedArchiveCannotBeCompared() throws IOException {
        start();
        var memory = home.resolve("math_research_public/MEMORY.md");
        var oldMain = ReviewDesk.template(book, id, 2, home, profile);
        Files.writeString(memory, "Current rules for the second edition.");
        assertThrows(IOException.class, () -> ReviewDesk.save(book, id, 2, home, profile,
                fill(oldMain, "stale", "过时的模板")));
        saveMain(2, "now", "现版证据第 2 行");
        String card = fill(ReviewDesk.previousTemplate(book, id, 2, home, profile), "check", "重审第 3 行");
        Files.writeString(memory, "Changed while editing.");
        assertFalse(ReviewDesk.canReassess(book, id, 2, home, profile));
        assertThrows(IOException.class, () -> ReviewDesk.savePrevious(book, id, 2, home, profile, card));
        Files.writeString(memory, "Current rules for the second edition.");
        assertTrue(ReviewDesk.canReassess(book, id, 2, home, profile));
        ReviewDesk.savePrevious(book, id, 2, home, profile, card);
        assertThrows(ReviewDesk.Unavailable.class, () -> ReviewDesk.savePrevious(book, id, 2, home, profile, card));
        assertThrows(IllegalArgumentException.class, () -> saveMain(2, "check", "不可复用副表编号"));
        Files.writeString(book.store().open(id).versions().getFirst().source(), "Changed.");
        var damaged = ReviewDesk.report(book, id, 2, home, profile);
        assertTrue(damaged.contains("前版重评未核"));
        assertFalse(damaged.contains("重评差"));
    }
}
