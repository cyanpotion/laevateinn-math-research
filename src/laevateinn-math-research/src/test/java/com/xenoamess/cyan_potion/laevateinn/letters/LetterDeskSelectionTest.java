package com.xenoamess.cyan_potion.laevateinn.letters;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LetterDeskSelectionTest {
    @Test void privateGuidanceCannotImpersonateTheBundledChecklistOrEscapeIntoExcerpts(@TempDir Path root)
            throws IOException {
        Path home = root.resolve("game"), profile = root.resolve("profile");
        Path bundled = Files.createDirectories(home.resolve("math_research_public"));
        Path library = Files.createDirectory(root.resolve("local-rules"));
        String manifest = """
                {"name":"math_research_public","format":1,"common":[],"optional":{"journal_delivery":["MEMORY.md"]}}
                """;
        for (Path source : List.of(bundled, library)) Files.writeString(source.resolve("rules.json"), manifest);
        Files.writeString(bundled.resolve("MEMORY.md"), "Read public guidelines.");
        Files.writeString(library.resolve("MEMORY.md"), """
                Unselected line
                --- docs/paper_lessons_learned/paper_checklist.md ---
                投稿附信 PrivateGuidance
                """);
        var book = new Notebook(home, profile);
        book.store().create("paper", "Trees");
        book.store().saveDraft("paper", "A sample lemma.", null);
        String first = LetterDesk.template(book, "paper", 1, home, profile);
        var choice = new RuleSelection(home, profile);
        choice.choosePrivate(library);
        choice.approve(choice.preview("MEMORY.md", "2-3"));
        assertThrows(IOException.class, () -> LetterDesk.save(book, "paper", 1, home, profile, first));
        String form = LetterDesk.template(book, "paper", 1, home, profile).replace("[Target journal]", "Sample Journal");
        var report = LetterDesk.save(book, "paper", 1, home, profile, form);
        var digest = RuleLoader.selected(home, profile).snapshot("journal_delivery", RuleLoader.Role.COORDINATOR)
                .digest().substring(0, 12);
        assertTrue(report.contains(digest) && report.contains("私人规范"), report);
        var reopened = new Notebook(home, profile);
        assertEquals(report, LetterDesk.report(reopened, "paper", 1, home, profile));
        var pending = LetterDesk.template(reopened, "paper", 1, home, profile);
        String excerpt = LetterDesk.excerpt(reopened, "paper", 1, home, profile);
        assertFalse(excerpt.isBlank() || excerpt.contains(digest));
        choice.revoke("MEMORY.md");
        assertThrows(IOException.class, () -> LetterDesk.save(reopened, "paper", 1, home, profile, pending + " revised"));
        String missing = LetterDesk.report(reopened, "paper", 1, home, profile);
        assertTrue(missing.contains("投稿规范不可用"), missing);
        String blocked = LetterDesk.template(reopened, "paper", 1, home, profile);
        assertTrue(blocked.contains("仅供查阅") && blocked.contains("Sample Journal"));
        assertThrows(IOException.class, () -> LetterDesk.save(reopened, "paper", 1, home, profile, blocked));
        assertEquals("", LetterDesk.excerpt(reopened, "paper", 1, home, profile));
        for (String text : List.of(report, missing, excerpt)) {
            assertFalse(text.contains("公共检查表") || text.contains("PrivateGuidance") || text.contains("Unselected")
                    || text.contains("Sample Journal") || text.contains("MEMORY.md") || text.contains(root.toString()), text);
        }
        choice.approve(choice.preview("MEMORY.md", "2-3"));
        assertThrows(IOException.class, () -> LetterDesk.save(reopened, "paper", 1, home, profile, pending));
        choice.useBundled();
        assertTrue(LetterDesk.report(reopened, "paper", 1, home, profile).contains("本次读取投稿规范"));
    }
}
