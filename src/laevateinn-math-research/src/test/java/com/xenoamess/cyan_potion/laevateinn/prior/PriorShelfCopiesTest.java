package com.xenoamess.cyan_potion.laevateinn.prior;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.LocalTopic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PriorShelfCopiesTest {
    @Test void comparisonAndDrawExclusionsReachRealTopicsAfterAThousandOtherPapers(@TempDir Path home)
            throws IOException {
        var notebook = new Notebook(home, home.resolve("profile"));
        var original = notebook.topics().add("Earlier study", "What happens at a leaf?");
        var prior = notebook.start(original.id(), "");
        notebook.saveDraft(prior.id(), 0, "Random walks on trees", "First proof.");
        var card = notebook.topics().add("Further work", "Is averaging sufficient?");
        var current = notebook.start(card.id(), "");
        notebook.saveDraft(current.id(), 0, "Random walks on trees", "Independent proof.");
        for (int i = 0; i < 1_000; i++) {
            Path folder = Files.createDirectory(notebook.collection().resolve("earlier-" + i));
            Files.writeString(folder.resolve("paper.json"), """
                    {"schema":1,"paper_id":"earlier-%d","title":"Orbit","versions":[]}
                    """.formatted(i));
        }
        var exclusions = notebook.topicShelf().localExclusions();
        assertTrue(exclusions.contains(original.question()));
        assertTrue(notebook.topics().knownOnShelf(original, exclusions));
        var report = PriorShelf.report(notebook, current.id(), 1);
        assertTrue(report.contains("排除本篇后比对 1001 项"), report);
        assertTrue(report.contains("题名接近度 100 / 100  ·  Earlier study"), report);
        assertFalse(report.contains(original.question()));
    }

    @Test void copiesCannotCrowdOutOtherPapersOrMergeDifferentIdsWithTheSameTitle(@TempDir Path home)
            throws IOException {
        var notebook = new Notebook(home, home.resolve("profile"));
        var current = new LocalTopic("current", "Random walks", "", "", false);
        for (int i = 0; i < 10; i++) {
            Path directory = Files.createDirectories(notebook.collection().resolve("folder-" + i));
            String id = i < 8 ? "same-paper" : "other-" + i;
            String title = i == 9 ? "Random walks on trees" : "Random walks";
            Files.writeString(directory.resolve("paper.json"), """
                    {"schema":1,"paper_id":"%s","title":"%s","versions":[]}
                    """.formatted(id, title));
        }
        String report = PriorShelf.compare(current, notebook.localTopics(Integer.MAX_VALUE));
        assertTrue(report.contains("排除本篇后比对 3 项，近似线索 3 项"), report);
        assertTrue(report.contains("有 3 项仅用书架题名比对"));
        assertTrue(report.contains("副本"));
        assertEquals(2, report.lines().filter(line -> line.endsWith("Random walks")).count());
        assertTrue(report.contains("Random walks on trees"));
        assertFalse(report.contains("仅显示前") || report.contains("same-paper") || report.contains("folder-"));
    }

    @Test void matchesTermsBeyondTheFormerPrefixWithoutQuotingPrivateFields() throws IOException {
        String filler = "the ".repeat(256);
        var current = new LocalTopic("current", filler + "percolation", filler + "lattice", filler + "kernel",
                false, filler + "planar graphs");
        String report = PriorShelf.compare(current, List.of(
                new LocalTopic("a", "first", filler + "percolation", "", false),
                new LocalTopic("b", "second", "", filler + "lattice", false),
                new LocalTopic("c", "third", "", "", false, filler + "planar graphs")));
        assertTrue(report.contains("近似线索 3 项"), report);
        assertTrue(report.contains("本篇书架题名 ↔ 对方题卡问题"), report);
        assertTrue(report.contains("本篇题卡问题 ↔ 对方笔记标题"), report);
        assertTrue(report.contains("摘要接近度 100 / 100  ·  third"), report);
        assertFalse(report.contains("lattice") || report.contains("planar graphs"));
    }

    @Test void aBetterMatchSurvivesRegardlessOfDirectoryOrderWithoutHidingDamage() throws IOException {
        var current = new LocalTopic("current", "Random walks", "", "", false, "Planar graphs");
        var partial = new LocalTopic("prior", "Random walks on trees", "", "", true);
        var best = new LocalTopic("prior", "旧稿", "", "", false, "Planar graphs");
        var other = new LocalTopic("prior", "手稿", "", "", true, "Planar graphs and forests");
        var rows = List.of(current, current, partial, best, other);
        String report = PriorShelf.compare(current, rows);
        assertEquals(report, PriorShelf.compare(current, rows.reversed()));
        assertTrue(report.contains("排除本篇后比对 1 项，近似线索 1 项"), report);
        assertTrue(report.contains("有 1 项材料损坏"));
        assertTrue(report.contains("另比对 1 份笔记摘要"));
        assertFalse(report.contains("仅用书架题名比对"));
        assertTrue(report.contains("摘要接近度 100 / 100  ·  旧稿"));
        assertFalse(report.contains("手稿") || report.contains("Random walks"));
    }
}
