package com.xenoamess.cyan_potion.laevateinn.prior;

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

class PriorDeskSelectionTest {
    @Test void evidenceIsBoundToTheApprovedSelectionAndNoFallbackIsReported(@TempDir Path root) throws IOException {
        Path home = root.resolve("game"), profile = root.resolve("profile");
        Path bundled = Files.createDirectories(home.resolve("math_research_public"));
        Path library = Files.createDirectory(root.resolve("local-rules"));
        String manifest = """
                {"name":"math_research_public","format":1,"common":[],"steps":{"1":["MEMORY.md"]}}
                """;
        for (Path source : List.of(bundled, library)) Files.writeString(source.resolve("rules.json"), manifest);
        Files.writeString(bundled.resolve("MEMORY.md"), "Read public guidelines.");
        Files.writeString(library.resolve("MEMORY.md"), "Unselected line\nExamine hypotheses\nCompare conclusions");
        var book = new Notebook(home, profile);
        book.store().create("paper", "Trees");
        book.store().saveDraft("paper", "A sample lemma.", null);
        var initial = PriorDesk.template(book, "paper", 1, home, profile);
        var choice = new RuleSelection(home, profile);
        choice.choosePrivate(library);
        choice.approve(choice.preview("MEMORY.md", "2"));
        assertTrue(PriorDesk.save(book, "paper", 1, home, profile, initial).startsWith("未保存"));
        String form = PriorDesk.template(book, "paper", 1, home, profile).replace("已查渠道=", "已查渠道=样本索引");
        assertTrue(PriorDesk.save(book, "paper", 1, home, profile, form).contains("已保存在本机"));

        var reopened = new Notebook(home, profile);
        var digest = RuleLoader.selected(home, profile).snapshot(1, RuleLoader.Role.COORDINATOR).digest().substring(0, 12);
        String report = PriorDesk.report(reopened, "paper", 1, home, profile);
        assertTrue(report.contains("第 1 步私人规范") && report.contains(digest), report);
        var pending = PriorDesk.template(reopened, "paper", 1, home, profile);
        choice.approve(choice.preview("MEMORY.md", "3"));
        assertTrue(PriorDesk.save(reopened, "paper", 1, home, profile, pending).startsWith("未保存"));
        String excerpt = PriorDesk.excerpt(reopened, "paper", 1, home, profile);
        assertTrue(excerpt.contains("登记时的规范不同"), excerpt);
        assertFalse(excerpt.contains(digest));
        choice.revoke("MEMORY.md");
        String missing = PriorDesk.report(reopened, "paper", 1, home, profile);
        assertTrue(missing.contains("规范不可用") && missing.contains("样本索引"), missing);
        assertFalse(missing.contains("公共规范"));
        String blocked = PriorDesk.template(reopened, "paper", 1, home, profile);
        assertTrue(blocked.contains("仅供查阅") && blocked.contains("样本索引"));
        assertTrue(PriorDesk.save(reopened, "paper", 1, home, profile, blocked).startsWith("未保存"));
        assertEquals("", PriorDesk.excerpt(reopened, "paper", 1, home, profile));
        for (String text : List.of(report, excerpt, missing)) {
            assertFalse(text.contains("MEMORY.md") || text.contains(root.toString()) || text.contains("Unselected")
                    || text.contains("hypotheses") || text.contains("conclusions"), text);
        }
        choice.approve(choice.preview("MEMORY.md", "2"));
        assertTrue(PriorDesk.save(reopened, "paper", 1, home, profile, pending).startsWith("未保存"));
        choice.useBundled();
        String restored = PriorDesk.report(reopened, "paper", 1, home, profile);
        assertTrue(restored.contains("第 1 步公共规范") && restored.contains("登记时的规范不同"), restored);
    }
}
