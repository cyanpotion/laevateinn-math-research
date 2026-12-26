package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The two papers intentionally have identical source bytes and citation coordinates. */
final class RefdeskFlowTest {
    @TempDir Path root;

    @Test void referenceEvidenceSurvivesRestartWithoutPromotingTheAuditOrCrossingPaperIds() throws Exception {
        Path home = Files.isDirectory(Path.of("math_research_public")) ? Path.of(".")
                : Path.of("src/laevateinn-math-research");
        Path profile = root.resolve("player"), shelf = root.resolve("collection");
        var opened = new Notebook(home, profile, shelf);
        String a = start(opened, "Diameter of trees"), b = start(opened, "Radius of trees");
        assertEquals(opened.store().readVersion(a, 1), opened.store().readVersion(b, 1));
        var run = opened.run(a).orElseThrow();
        Path history = opened.store().open(a).directory().resolve(".git/logs/HEAD");
        String commits = Files.readString(history);
        String template = StudioAssistantActions.template("refdesk", opened, a, 1, home, profile);
        String source = "10.1234/example";
        String first = "L1:7 | Trees | " + source + " | p. 2 | 路径引理的假设待比对";
        String manual = "手录:附录图一 | Figure | 书目:图例集 | Fig. 1 | 示意图说明";
        String form = template.replace("L1:7 | Trees |  |  |", first) + manual + "\n";
        String saved = StudioAssistantActions.save("refdesk", opened, a, 1, home, profile,
                form.replace("\n", "\r\n"));
        assertTrue(saved.contains("已保存本机证据"));
        assertTrue(saved.contains("已登记 2 项"));
        assertTrue(saved.contains("缺项 1 处"));

        var restarted = new Notebook(home, profile, shelf);
        String reopened = StudioAssistantActions.template("refdesk", restarted, a, 1, home, profile);
        assertTrue(reopened.contains(first) && reopened.contains(manual));
        String complete = reopened.replace("L2:7 | Trees |  |  |",
                "L2:7 | Trees | " + source + " | p. 5 | 另一个主张的定位");
        StudioAssistantActions.save("refdesk", restarted, a, 1, home, profile, complete);
        assertThrows(IOException.class, () ->
                StudioAssistantActions.save("refdesk", opened, a, 1, home, profile, form));
        assertThrows(IOException.class, () ->
                StudioAssistantActions.save("refdesk", restarted, b, 1, home, profile, complete));

        var finalView = new Notebook(home, profile, shelf);
        String report = StudioAssistantActions.report("refdesk", finalView, a, 1, home, profile);
        assertTrue(report.contains("第 6 步规范版本"));
        assertTrue(report.contains("已登记 3 项") && report.contains("缺项 0 处"));
        assertTrue(report.contains("独立盲核  ·  待核"));
        assertFalse(report.contains(source) || report.contains("示意图说明"));
        assertEquals(run, finalView.run(a).orElseThrow());
        assertEquals(commits, Files.readString(history));
        String other = StudioAssistantActions.template("refdesk", finalView, b, 1, home, profile);
        assertFalse(other.contains(first) || other.contains(manual) || other.contains("另一个主张"));
        assertTrue(StudioAssistantActions.report("refdesk", finalView, b, 1, home, profile).contains("已登记 0 项"));
    }

    private static String start(Notebook notebook, String topic) throws IOException {
        var card = notebook.topics().add(topic, "What can we show about " + topic + "?");
        String id = notebook.start(card.id(), "stable").id();
        notebook.saveDraft(id, 0, "Paths in trees", "\\cite{Trees}\n\\cite{Trees}\n\\bibitem{Trees} Sample.");
        return id;
    }
}
