package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class ClaimsFlowTest {
    private static final Path GAME = Files.isDirectory(Path.of("math_research_public"))
            ? Path.of(".") : Path.of("src/laevateinn-math-research");

    @Test void identicalDraftsKeepDistinctHandwrittenAnnotationsAcrossRestart(@TempDir Path home) throws IOException {
        var profile = home.resolve("profile");
        var library = home.resolve("papers");
        var notebook = new Notebook(home, profile, library);
        String first = draft(notebook, "Path length", "How many edges does a path on n vertices contain?");
        String second = draft(notebook, "Path parity", "Which paths have even length?");
        String length = "P1｜1｜The length is n - 1.｜n vertices｜｜Count adjacent pairs｜Path.length";
        String parity = "P2｜2｜The length is even.｜n odd｜P1｜Use the first equality｜Path.parity";
        String form = StudioAssistantActions.template("claims", notebook, first, 1, GAME, profile)
                + length + "\n" + parity + "\n";
        String other = StudioAssistantActions.template("claims", notebook, second, 1, GAME, profile)
                + length.replace("Count adjacent pairs", "Induction on n") + "\n";
        assertThrows(IOException.class,
                () -> StudioAssistantActions.save("claims", notebook, second, 1, GAME, profile, form));
        String saved = StudioAssistantActions.save("claims", notebook, first, 1, GAME, profile, form);
        assertTrue(saved.contains("P2 · 第 2 行 · 依赖 P1"), saved);
        StudioAssistantActions.save("claims", notebook, second, 1, GAME, profile, other);

        var reopened = new Notebook(home, profile, library);
        String report = StudioAssistantActions.report("claims", reopened, first, 1, GAME, profile);
        assertTrue(report.contains("已标注 2 项"), report);
        assertTrue(report.contains("P2 · 第 2 行 · 依赖 P1"), report);
        assertFalse(report.contains("Count adjacent pairs"));
        String draft = StudioAssistantActions.template("claims", reopened, first, 1, GAME, profile);
        assertTrue(draft.contains(length + "\n" + parity));
        assertFalse(draft.contains("Induction on n"));

        String otherReport = StudioAssistantActions.report("claims", reopened, second, 1, GAME, profile);
        assertTrue(otherReport.contains("已标注 1 项"), otherReport);
        String otherDraft = StudioAssistantActions.template("claims", reopened, second, 1, GAME, profile);
        assertTrue(otherDraft.contains("Induction on n"));
        assertFalse(otherDraft.contains("Path.parity"));
    }

    private static String draft(Notebook notebook, String topic, String question) throws IOException {
        var card = notebook.topics().add(topic, question);
        String id = notebook.start(card.id(), "stable").id();
        notebook.saveDraft(id, 0, "Paths", "A path on n vertices has n - 1 edges.\nFor odd n its length is even.");
        return id;
    }
}
