package com.xenoamess.cyan_potion.laevateinn.letters;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LetterScopeTest {
    @Test void locatesContributionSentencesInTheSelectedEditionWithoutPublishingThem(@TempDir Path root)
            throws IOException {
        Path profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        String id = notebook.start(notebook.topics().add("Trees", "Describe leaves").id(), "stable").id();
        notebook.saveDraft(id, "Trees and leaves",
                "Introduction\n**Theorem 2.1.** If a finite tree has at least two vertices, it has a leaf.");
        var game = Path.of(".");
        String form = LetterDesk.template(notebook, id, 1, game, profile).replace(
                "[Explain the contribution and the assumptions of the main result.]",
                "Our main object is a tree. We show that it has a leaf (Theorem 2.1).\n"
                        + "We prove the result only if the hypotheses of Theorem 2.1 hold.");
        String saved = LetterDesk.save(notebook, id, 1, game, profile, form);
        assertTrue(saved.contains("第 5 行第 2 句，请对照正文第 2 行。标题行含条件标记"), saved);
        assertTrue(saved.contains("第 6 行第 1 句，请对照正文第 2 行。\n"), saved);
        assertFalse(saved.contains("tree"));
        assertFalse(LetterDesk.excerpt(notebook, id, 1, game, profile).contains("贡献句定位"));
        notebook.saveDraft(id, "A revised manuscript", "Theorem 2.1. All trees are connected.");
        assertEquals(saved, LetterDesk.report(notebook, id, 1, game, profile));
        assertFalse(LetterDesk.report(notebook, id, 2, game, profile).contains("第 5 行第 2 句"));
    }

    @Test void laterStatementsAndChecklistLinesStayVisibleWithoutTheirContents() {
        String label = "Theorem 1000001.2.3.4.5.6";
        String notes = "Introduction\n" + label + ". If the graph is connected, a path exists.";
        String letter = "We show that a path exists.\n".repeat(20) + "By " + label + ", it follows.";
        String report = LetterScope.report(notes, letter, null);
        assertEquals(21, report.lines().filter(line -> line.startsWith("附信第")).count());
        assertTrue(report.contains("附信第 21 行第 1 句，请对照正文第 2 行。标题行含条件标记"));
        assertFalse(report.contains("graph"));
        assertFalse(report.contains("path"));
        String checklist = "--- docs/paper_lessons_learned/paper_checklist.md ---\n"
                + "投稿信 Private\n".repeat(7) + "--- other.md ---\n投稿信";
        assertEquals("\n投稿信相关要求见公共检查表第 1、2、3、4、5、6、7 行。", LetterScope.guidance(checklist));
    }

    @Test void duplicateMissingOrMultipleNumbersDoNotProduceAFictitiousLocation() {
        String notes = "Theorem 1. First\nTheorem 1. Second\nLemma 1. Third\n";
        String letter = "We show X by Theorem 1.\nBy Theorem 3, Y.\nBy Lemma 1 and Theorem 4, Z.\n"
                + "We prove W.\nSee Lemma 1.";
        String report = LetterScope.report(notes, letter, null);
        assertEquals(3, report.lines().filter(line -> line.contains("未能按编号唯一定位")).count(), report);
        assertTrue(report.contains("请定位原稿中对应的结论及条件"));
        assertTrue(report.contains("请对照正文第 3 行"));
        assertFalse(report.contains("请对照正文第 1 行"));
        assertFalse(report.contains("请对照正文第 2 行"));
        assertTrue(LetterScope.report(null, letter, null).contains("手动比对"));
    }

    @Test void currentChecklistLocationIsReadAgainAndEditingAcrossRuleVersionsIsRejected(@TempDir Path root)
            throws IOException {
        var bundled = Path.of("math_research_public");
        var files = new RuleLoader(bundled).snapshot("journal_delivery", RuleLoader.Role.COORDINATOR).paths();
        for (String name : files) {
            var output = root.resolve(bundled).resolve(name);
            Files.createDirectories(output.getParent());
            Files.copy(bundled.resolve(name), output);
        }
        Path profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        String id = notebook.start(notebook.topics().add("Topic", "Question").id(), "stable").id();
        notebook.saveDraft(id, "Title", "Body.");
        var list = root.resolve(bundled).resolve("docs/paper_lessons_learned/paper_checklist.md");
        Files.writeString(list, "# Checks\n- 投稿信及署名请复核。");
        String form = LetterDesk.template(notebook, id, 1, root, profile);
        assertTrue(LetterDesk.report(notebook, id, 1, root, profile).contains("公共检查表第 2 行"));
        Files.writeString(list, "# Checks\n- 投稿附信请按新规则对照。\n- 投稿信 Synthetic private content");
        String revised = LetterDesk.report(notebook, id, 1, root, profile);
        assertTrue(revised.contains("公共检查表第 2、3 行"));
        assertFalse(revised.contains("Synthetic"));
        assertThrows(IOException.class, () -> LetterDesk.save(notebook, id, 1, root, profile, form));
        assertFalse(Files.exists(profile.resolve("letters")));
    }
}
