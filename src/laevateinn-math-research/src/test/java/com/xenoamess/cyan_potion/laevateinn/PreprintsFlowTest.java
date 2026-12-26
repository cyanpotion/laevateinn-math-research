package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

/** Real dispatcher and local Git papers. No release client or remote account participates. */
final class PreprintsFlowTest {
    private static final String KEY = "preprints";
    private static final Path HOME = Files.isDirectory(Path.of("math_research_public"))
            ? Path.of(".") : Path.of("src/laevateinn-math-research");
    @TempDir Path root;

    private static String paper(Notebook notebook, String topic) throws IOException {
        String id = notebook.start(notebook.topics().add(topic, topic + "的边数是多少？").id(), "stable").id();
        notebook.saveDraft(id, 0, "Trees", "A tree on n vertices has n - 1 edges.");
        return id;
    }

    @Test void twoAuthorsAndMultilineDisclosureStayWithOneEditionAcrossRestarts() throws Exception {
        Path profile = root.resolve("player");
        Path shelf = root.resolve("本机论文库");
        var room = new Notebook(HOME, profile, shelf);
        String trees = paper(room, "简单树");
        String paths = paper(room, "无向路");
        Path head = room.store().open(trees).directory().resolve(".git/refs/heads/master");
        String commit = Files.readString(head);
        byte[] bytes = room.store().readPdf(trees, 1, 32 * 1024 * 1024);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String rules = new RuleLoader(HOME.resolve("math_research_public"))
                .snapshot("zenodo_preprint", RuleLoader.Role.COORDINATOR).digest().substring(0, 12);

        String initial = StudioAssistantActions.template(KEY, room, trees, 1, HOME, profile);
        String fields = initial.replace("本机账号=", "本机账号=sandbox-test")
                .replace("作者=", "作者=Example, Rowan|Sample Institute|\n作者=Demo, Taylor||")
                .replace("英文题名=", "英文题名=Edges of rooted trees")
                .replace("摘要=", "摘要=We enumerate tree edges.\n|This includes the one-vertex case.")
                .replace("AI 披露=", "AI 披露=Editing assistance for the abstract.\n|Authors checked every change.")
                .replace("关键词=", "关键词=tree;graph")
                .replace("日期=", "日期=2024-04-07")
                .replace("许可=", "许可=cc-by-4.0");
        String accepted = StudioAssistantActions.save(KEY, room, trees, 1, HOME, profile, fields);
        assertTrue(accepted.startsWith("已保存"), accepted);
        assertTrue(accepted.contains("必填项已填写"));
        assertTrue(accepted.contains("2 位作者"));
        assertTrue(accepted.contains("未上传"));
        assertEquals(commit, Files.readString(head));
        assertTrue(StudioAssistantActions.save(KEY, room, paths, 1, HOME, profile, fields).startsWith("未保存"));
        assertTrue(StudioAssistantActions.save(KEY, room, trees, 1, HOME, profile, initial).startsWith("未保存"));

        var restarted = new Notebook(HOME, profile, shelf);
        String report = StudioAssistantActions.report(KEY, restarted, trees, 1, HOME, profile);
        assertTrue(report.contains(rules));
        assertTrue(report.contains(digest));
        assertTrue(report.contains("本机形式化待核实"));
        assertTrue(report.contains("纯文本预览"));
        assertFalse(report.contains("sandbox-test"));
        assertFalse(report.contains("Sample Institute"));
        String restored = StudioAssistantActions.template(KEY, restarted, trees, 1, HOME, profile);
        assertTrue(restored.contains("作者=Example, Rowan|Sample Institute|\n作者=Demo, Taylor||"));
        assertTrue(restored.contains("摘要=We enumerate tree edges.\n|This includes the one-vertex case."));
        assertTrue(restored.contains("AI 披露=Editing assistance for the abstract.\n|Authors checked every change."));
        String other = StudioAssistantActions.template(KEY, restarted, paths, 1, HOME, profile);
        assertFalse(other.contains("sandbox-test"));
        assertFalse(other.contains("Rowan"));

        room.saveDraft(trees, 1, "Revised trees", "Count the edges by deleting leaves.");
        assertThrows(IOException.class,
                () -> StudioAssistantActions.save(KEY, restarted, trees, 1, HOME, profile, restored));
        assertTrue(StudioAssistantActions.save(KEY, restarted, trees, 2, HOME, profile, restored).startsWith("未保存"));
        assertFalse(StudioAssistantActions.template(KEY, restarted, trees, 2, HOME, profile).contains("Rowan"));
        assertEquals(report, StudioAssistantActions.report(KEY, restarted, trees, 1, HOME, profile));
        assertFalse(Files.exists(profile.resolve("publications")));
        assertEquals(1, restarted.run(trees).orElseThrow().step());
    }
}
