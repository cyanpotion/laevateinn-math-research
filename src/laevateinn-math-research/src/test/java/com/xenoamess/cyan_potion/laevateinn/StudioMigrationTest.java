package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class StudioMigrationTest {
    @TempDir Path temp;

    private Path old() { return temp.resolve("private-source-folder"); }
    private Path shelf() { return temp.resolve("current-library"); }

    private String report(Path source, Path collection) throws IOException {
        var book = new Notebook(temp, temp.resolve("profile"), collection);
        return LegacyImport.plan(source, book, StudioMigration::report).report();
    }

    private void file(String relative, String text) throws IOException {
        var path = old().resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    @Test void theChecksBelongToTheExactFormAndSourceChangesStillStopTheCopy() throws Exception {
        file("papers/Tree/main.tex", "Original material.");
        var book = new Notebook(temp, temp.resolve("profile"), shelf());
        var formats = new AtomicInteger();
        var plan = LegacyImport.plan(old(), book, inspection -> {
            formats.incrementAndGet();
            assertEquals(1, inspection.preview().papers().size());
            assertEquals(1, inspection.comparisons().getFirst().row().number());
            return StudioMigration.report(inspection);
        });
        file("papers/Tree/main.tex", "Changed after review.");
        file("papers/Tree/other.pdf", "invalid PDF");
        String form = plan.template().replaceFirst("选择=", "选择=1");
        assertTrue(form.endsWith(plan.report()) && plan.report().contains("可预选主稿"));
        assertFalse(form.contains("PDF 文件头异常"));
        assertThrows(IOException.class, () -> plan.selectForm(form.replace("旧稿检查结果", "edited")));
        var selection = plan.selectForm(form.replace("\n", "\r\n"));
        assertEquals(LegacyImport.Status.CHANGED, selection.run().items().getFirst().status());
        assertEquals(1, formats.get(), "Only the initial read-only scan should render a report");
        assertTrue(book.store().list().isEmpty());
    }

    @Test void separatesManuscriptsReadOnlyCopiesAndMissingMaterials() throws Exception {
        file("papers/Tree Læ/main.tex", "A private proof.");
        file("papers/Tree Læ/lean/lean-toolchain", "leanprover/lean4:v4.23.0");
        file("papers/Torus/main.pdf", "%PDF-1.6\n%%EOF");
        file("papers/INDEX.md", "[A](./Tree%20Læ/)\n[Z](./Unavailable/)");
        file(".gitmodules", "[submodule \"x\"]\n path = papers/Empty\n");
        Files.createDirectories(old().resolve("papers/Empty"));
        var result = report(old(), shelf());
        assertTrue(result.contains("候选 4 项，索引登记 2 项，子模块登记 1 项，发现目录 3 个"));
        assertTrue(result.contains("资料不全  ·  2 项"));
        assertTrue(result.contains("可预选只读 PDF  ·  1 项"));
        assertTrue(result.contains("可预选主稿  ·  1 项"));
        assertTrue(result.contains("Tree Læ") && result.contains("Lean v4.23.0"));
        assertFalse(result.contains("private-source-folder"));
        assertFalse(result.contains("A private proof."));
        assertFalse(Files.exists(shelf()));
    }

    @Test void checksShelfWithoutRevealingTitlesOrPrivateContent() throws Exception {
        file("papers/A/main.tex", "Do not disclose this.");
        file("papers/A/research/state.json", """
                {"paper_id":"test-id","title":"Secret title","stage":"D:/confidential/path","author":"Test person"}
                """);
        file("papers/B/main.tex", "Do not disclose this.");
        file("papers/B/private/contact.txt", "secret@example.invalid");
        var target = Files.createDirectories(shelf().resolve("paper-test-id")).resolve("paper.json");
        var json = """
                {"schema":1,"paper_id":"test-id","title":"Secret title","versions":[]}
                """;
        Files.writeString(target, json);
        String result = report(old(), shelf());
        assertTrue(result.contains("待核对冲突  ·  2 项"));
        assertTrue(result.contains("当前书架有同一编号") && result.contains("当前书架有同名论文"));
        assertTrue(result.contains("旧库主稿或 PDF 内容相同"));
        assertTrue(result.contains("已排除私密或隐藏项目"));
        assertFalse(result.contains("Secret title") || result.contains("D:/") || result.contains("test-id"));
        assertFalse(result.contains("Do not disclose") || result.contains("@") || result.contains("Test person"));
        assertFalse(result.contains(temp.toString()));
        assertEquals(json, Files.readString(target));
    }

    @Test void summarizesOmissionsAndBoundsReportSize() throws Exception {
        for (int i = 0; i < 24; i++) file("papers/task" + i + "/main.tex", "Synthetic " + i);
        file("papers/Broken/main.pdf", "not a pdf");
        file("papers/Trigonometry/main.tex", "\\author{Private Name}");
        file(".gitmodules", "path = ../private-source-folder");
        var report = report(old(), shelf());
        assertTrue(report.contains("可预选主稿  ·  24 项"));
        assertTrue(report.contains("另有 4 项未展开"));
        assertTrue(report.contains("PDF 文件头异常"));
        assertTrue(report.contains("不安全的路径已跳过"));
        assertTrue(report.contains("可能含身份或凭据信息"));
        assertFalse(report.contains("private-source-folder") || report.contains("Private Name"));
    }

    @Test void distinctIdsKeepSameTitleManuscriptsSelectableWithoutAnIndex() throws Exception {
        for (var name : java.util.List.of("Tree", "Cycle")) {
            file("papers/" + name + "/main.tex", "Proof " + name);
            file("papers/" + name + "/research/state.json",
                    "{\"paper_id\":\"hidden-" + name + "\",\"title\":\"Shared private title\"}");
        }
        file(".gitmodules", "path = papers/Undisclosed\nurl = https://invalid.example/secret");
        String summary = report(old(), shelf());
        assertTrue(summary.contains("INDEX.md") && summary.contains("仍可按本机目录预览"));
        assertTrue(summary.contains("子模块未检出") && summary.contains("本机已检出的副本"));
        assertTrue(summary.contains("可预选主稿  ·  2 项") && summary.contains("同名不同编号"));
        assertFalse(summary.contains("待核对冲突") || summary.contains("Undisclosed") || summary.contains("hidden-")
                || summary.contains("Shared private title") || summary.contains("invalid.example"));

        file("papers/Tree/research/state.json", "{\"title\":\"Shared private title\"}");
        String uncertain = report(old(), shelf());
        assertTrue(uncertain.contains("待核对冲突  ·  2 项") && uncertain.contains("请先核对原稿编号和来源"));
        assertFalse(uncertain.contains("同名不同编号"));
        assertFalse(Files.exists(shelf()));
    }

    @Test void localErrorsDoNotLeakPaths() throws Exception {
        Files.createDirectories(old());
        assertTrue(report(old(), shelf()).contains("未找到候选论文"));
        var overlap = assertThrows(IOException.class, () -> report(old(), old().resolve("nested")));
        assertFalse(overlap.toString().contains("private-source-folder"));
        var missing = assertThrows(IOException.class, () -> report(old().resolve("missing"), shelf()));
        assertFalse(missing.toString().contains("private-source-folder"));
        assertNull(missing.getCause());
        assertThrows(IOException.class, () -> report(Path.of("project"), shelf()));
    }

    @Test void damagedTargetOccupiesTheNameWithoutImplyingAnImport() throws Exception {
        file("papers/First/main.tex", "An example.");
        file("papers/First/research/state.json", "{\"paper_id\":\"private-123\"}");
        file("papers/Second/main.tex", "A different example.");
        Path broken = Files.createDirectories(shelf().resolve("paper-private-123")).resolve("paper.json");
        Files.writeString(broken, "{\"title\":\"undisclosed");
        String summary = report(old(), shelf());
        assertTrue(summary.contains("未迁入论文") && summary.contains("未启动研究"));
        assertTrue(summary.contains("待核对冲突  ·  1 项") && summary.contains("可预选主稿  ·  1 项"));
        assertTrue(summary.contains("目标目录名已占用") && summary.contains("检查论文库"));
        assertFalse(summary.contains("当前书架有同一编号"));
        assertFalse(summary.contains("private-123") || summary.contains("undisclosed"));
        assertEquals("{\"title\":\"undisclosed", Files.readString(broken));
    }

    @Test void explainsHowToRecoverEmptySourcesAndInvalidPdfs() throws Exception {
        file("papers/One/main.tex", "");
        file("papers/Two/main.pdf", "not a PDF");
        file("papers/Three/section.tex", "A chapter.");
        String summary = report(old(), shelf());
        assertTrue(summary.contains("主稿为空") && summary.contains("从备份恢复"));
        assertTrue(summary.contains("重新导出 PDF"));
        assertTrue(summary.contains("核对主稿文件名"));
        assertFalse(summary.contains("可预选"));
        assertFalse(Files.exists(shelf()));
    }
}
