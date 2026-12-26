package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DraftComparisonTest {
    @TempDir Path home;

    @Test void partialFormChecksTheSelectedEditionWithoutEchoingEitherText() throws IOException {
        Path profile = home.resolve("profile");
        Notebook book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Paths", "How many paths?").id(), "stable").id();
        book.saveDraft(id, "Counting paths", "## Abstract\nWe count\npaths of length n.\n## Introduction\nBody");
        String form = PreprintDesk.template(book, id, 1, home, profile)
                .replace("英文题名=", "英文题名=Counting paths")
                .replace("摘要=", "摘要=We count paths of length n.");
        String review = PreprintDesk.save(book, id, 1, home, profile, form);
        assertTrue(review.startsWith("已保存") && review.contains("待补充"), review);
        assertTrue(review.contains("题名相符") && review.contains("摘要相符"), review);
        assertFalse(PreprintDesk.excerpt(book, id, 1, home, profile).contains("逐字对照"));

        book.saveDraft(id, "Counting walks", "Abstract: We count paths of length N.\nKeywords: walks\nBody");
        String later = PreprintDesk.template(book, id, 2, home, profile);
        assertFalse(later.contains("Counting paths"));
        String current = PreprintDesk.save(book, id, 2, home, profile, later
                .replace("英文题名=", "英文题名=Counting paths")
                .replace("摘要=", "摘要=We count paths of length n."));
        assertTrue(current.contains("题名有差异") && current.contains("摘要有差异"), current);
        String history = PreprintDesk.report(new Notebook(home, profile), id, 1, home, profile);
        assertTrue(history.contains("题名相符") && history.contains("摘要相符"), history);
        for (String report : List.of(review, current, history)) {
            assertFalse(report.contains("Counting") || report.contains("length"));
        }
    }

    @Test void plainMarkdownAndTexUseExplicitBoundariesAndNeverAssumeTheFirstParagraph() {
        var fields = ReleaseMetadata.parse("摘要=First line\n|Second.");
        for (String body : List.of("Abstract\nFirst line Second.\n1. Introduction\nText",
                "\\begin{abstract}\nFirst line\nSecond.\n\\end{abstract}\nText",
                "# Abstract\nFirst line Second.\n# Methods\nText")) {
            var report = DraftComparison.report(new Notebook.Draft("Example", body), fields);
            assertTrue(report.contains("题名待填写") && report.contains("摘要相符"), report);
        }
        for (String body : List.of("First line Second.", "Abstract: First line Second.",
                "## Abstract\nFirst line Second.\n## Methods\n## Abstract\nText",
                "\\begin{abstract}\nFirst line Second.\nIntroduction\nMore text",
                "~~~\nAbstract: First line Second.\nKeywords: example\n~~~")) {
            var report = DraftComparison.report(new Notebook.Draft("Example", body), fields);
            assertTrue(report.contains("摘要需人工定位"), report);
        }
    }
}
