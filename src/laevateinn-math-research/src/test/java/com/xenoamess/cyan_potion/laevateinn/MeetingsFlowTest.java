package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the real desktop form bindings and per-paper Git workspaces using two synthetic drafts. */
final class MeetingsFlowTest {
    @TempDir Path root;
    private final Path home = Files.isDirectory(Path.of("math_research_public"))
            ? Path.of(".") : Path.of("src/laevateinn-math-research");
    private Path profile;
    private Notebook desk;

    @Test void resumeManualRoundAndArchiveWithoutCarryingNotesIntoAnotherPaperOrEdition() throws IOException {
        profile = Files.createDirectory(root.resolve("研究员"));
        desk = open();
        String first = start("Path lengths", "How long is a path?");
        String other = start("Path degrees", "Which degrees occur in paths?");
        var checkpoint = desk.run(first);
        String topic = form(first).replace("议题=", "议题=每条路恰有两个度为一的顶点")
                .replace("条件=", "条件=有限非空路").replace("位置=", "位置=第 1 页猜想")
                .replace("研究者、怀疑者", "审稿人、形式化专家");
        assertThrows(IOException.class, () -> save(other, topic));
        assertTrue(save(first, topic).contains("缺少审稿人、形式化专家"));

        String review = form(first).replace("立场=待核", "立场=支持")
                .replace("批注=", "批注=首尾各有一条邻边").replace("复核=", "复核=核对路长限制");
        assertFalse(save(first, review).contains("首尾各有一条邻边"));
        desk = open();
        assertFalse(report(first, 1).contains("首尾各有一条邻边"));
        String reply = form(first);
        assertTrue(reply.contains("发言=形式化专家"));
        String combined = save(first, reply.replace("立场=待核", "立场=反例")
                .replace("批注=", "批注=单顶点路的顶点度为零").replace("复核=", "复核=检查零边情形"));
        assertTrue(combined.contains("首尾各有一条邻边"));
        assertTrue(combined.contains("单顶点路的顶点度为零"));
        assertTrue(combined.contains("仍有异议"));
        String closing = form(first).replace("操作=批注", "操作=归档").replace("复核=", "复核=补充正长度条件");
        assertTrue(save(first, closing).contains("已归档"));

        desk = open();
        String archived = report(first, 1);
        assertTrue(archived.contains("补充正长度条件"));
        assertTrue(archived.contains("单顶点路的顶点度为零"));
        assertEquals(checkpoint, desk.run(first));
        assertEquals(1, desk.store().open(first).versions().size());
        assertFalse(report(other, 1).contains("单顶点路"));
        assertTrue(form(other).contains("操作=新建"));
        String stale = form(first).replace("回看=", "回看=1/1");
        assertTrue(save(first, stale).contains("首尾各有一条邻边"));
        desk.saveDraft(first, 1, "Paths", "Assume the path has positive length.");
        assertThrows(IOException.class, () -> save(first, stale));
        assertEquals(archived, report(first, 1));
        assertFalse(report(first, 2).contains("单顶点路"));
    }

    private Notebook open() throws IOException {
        return new Notebook(home, profile, root.resolve("论文集合"));
    }

    private String start(String title, String question) throws IOException {
        var card = desk.topics().add(title, question);
        String id = desk.start(card.id(), "stable").id();
        desk.saveDraft(id, 0, "Paths", "Conjecture. Every finite path has two vertices of degree one.");
        return id;
    }

    private String form(String id) throws IOException {
        return StudioAssistantActions.template("meetings", desk, id, 1, home, profile);
    }

    private String save(String id, String form) throws IOException {
        return StudioAssistantActions.save("meetings", desk, id, 1, home, profile, form);
    }

    private String report(String id, int edition) throws IOException {
        return StudioAssistantActions.report("meetings", desk, id, edition, home, profile);
    }
}
