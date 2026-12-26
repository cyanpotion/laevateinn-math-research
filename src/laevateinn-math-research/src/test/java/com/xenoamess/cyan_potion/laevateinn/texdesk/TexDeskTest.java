package com.xenoamess.cyan_potion.laevateinn.texdesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TexDeskTest {
    @TempDir Path home;
    private Notebook notebook;
    private Path profile;
    private Path paper;
    private String id;
    private static final String TEX = "\\documentclass{article}\n\\begin{document}\n"
            + "The secret triangle has $n$ sides.\n\\end{document}\n";

    private void start() throws IOException {
        profile = home.resolve("profile");
        notebook = new Notebook(home, profile);
        var fresh = notebook.start(notebook.topics().add("Tree", "How many leaves?").id(), "stable");
        paper = fresh.directory();
        id = fresh.id();
    }

    private void draft() throws IOException {
        start();
        notebook.saveDraft(id, "Tree", "Upper bound.");
    }

    private String show(int edition) throws IOException {
        return TexDesk.report(notebook, id, edition, home, profile);
    }

    private String form(int edition, String source) throws IOException {
        return TexDesk.template(notebook, id, edition, home, profile).lines().findFirst().orElseThrow()
                + "\r\n" + source;
    }

    private String save(int edition, String input) throws IOException {
        return TexDesk.save(notebook, id, edition, home, profile, input);
    }

    private String head() throws IOException {
        return Files.readString(paper.resolve(".git/refs/heads/master"));
    }

    private static String receipt(String report) {
        String name = report.lines().filter(line -> line.startsWith("research/texdesk/"))
                .findFirst().orElseThrow(() -> new AssertionError(report));
        assertTrue(name.matches("research/texdesk/v[0-9]{3}/r[0-9]{4}-[0-9a-f]{64}\\.tex"));
        return name;
    }

    @Test
    void manualCopiesAreCommittedAndNeverReplaceThePreviewOrAdvanceTheRun() throws Exception {
        draft();
        String note = notebook.store().readVersion(id, 1);
        var run = notebook.run(id);
        Path pdf = notebook.store().pdf(id, 1).orElseThrow();
        byte[] preview = Files.readAllBytes(pdf);
        String before = head();
        assertTrue(show(1).contains("尚无手写"));
        String initial = TexDesk.template(notebook, id, 1, home, profile);
        assertTrue(initial.endsWith(note));
        assertTrue(save(1, initial).contains("未新增"));
        assertEquals(before, head());

        String report = save(1, form(1, TEX));
        assertTrue(report.contains("本地 Git"));
        assertTrue(report.contains("未编译"));
        assertFalse(report.contains(home.toString()));
        assertFalse(report.contains("secret"));
        String file = receipt(report);
        assertTrue(file.contains("v001/r0001-"));
        assertEquals(TEX, Files.readString(paper.resolve(file)));
        assertNotEquals(before, head());
        String first = head();

        notebook = new Notebook(home, profile);
        assertEquals(file, receipt(show(1)));
        String latest = TexDesk.template(notebook, id, 1, home, profile);
        assertTrue(latest.endsWith(TEX));
        assertTrue(save(1, latest).contains("未新增"));
        assertEquals(first, head());
        String corrected = TEX.replace("$n$", "three").replace("\n", "\r\n");
        String next = receipt(save(1, form(1, corrected)));
        assertNotEquals(first, head());
        assertTrue(next.contains("v001/r0002-"));
        assertEquals(corrected, Files.readString(paper.resolve(next)));
        assertEquals(TEX, Files.readString(paper.resolve(file)));
        assertEquals(note, notebook.store().readVersion(id, 1));
        assertArrayEquals(preview, Files.readAllBytes(pdf));
        assertEquals(1, notebook.store().open(id).versions().size());
        assertEquals(run, notebook.run(id));
    }

    @Test
    void staleEditorAndWrongEditionCannotAppend() throws Exception {
        draft();
        String stale = form(1, TEX);
        String first = receipt(save(1, stale));
        assertTrue(save(1, stale + "% More").contains("已变化"));
        assertTrue(save(1, TEX).contains("未保存"));
        String firstForm = form(1, TEX + "% New");
        notebook.saveDraft(id, "Bounds", "Another observation.");
        String before = head();
        assertTrue(save(1, firstForm).contains("仅供阅读"));
        assertTrue(save(2, firstForm).contains("已变化"));
        assertEquals(before, head());
        assertTrue(show(2).contains("尚无手写"));
        assertTrue(receipt(save(2, form(2, TEX))).contains("v002/r0001-"));
        assertEquals(first, receipt(show(1)));
        assertEquals(TEX, Files.readString(paper.resolve(first)));
    }

    @Test
    void preflightBlocksExternalActionsAndEscapesBeforeWritingButKeepsEditableWarnings() throws Exception {
        draft();
        String before = head();
        for (String command : List.of("\\write18{secret}", "\\input{../secret}", "\\openout0=secret")) {
            String warning = save(1, form(1, TEX.replace("The secret", command)));
            assertTrue(warning.contains("未保存") && warning.contains("第 3 行"), warning);
            assertFalse(warning.contains("secret"));
        }
        assertEquals(before, head());
        assertFalse(Files.exists(paper.resolve("research/texdesk")));
        String issue = TEX.replace("The secret", "\\ref{secret}");
        String result = save(1, form(1, issue));
        assertTrue(result.contains("第 3 行"));
        assertTrue(result.contains("无法保证执行安全"));
        assertFalse(result.contains("secret"));
        assertEquals(issue, Files.readString(paper.resolve(receipt(result))));
        assertTrue(show(1).contains("标签"));
    }

    @Test
    void credentialsNamesAndInvalidTextNeverEnterGit() throws Exception {
        draft();
        String before = head();
        for (String source : List.of("\\author{Private}", "\\affil{Private}", "% name@example.invalid",
                "% 0000-0000-0000-000X", "% API_KEY=Private", "\u0000", "\uD800", "  ", "x".repeat(2097153))) {
            String result = save(1, form(1, source));
            assertTrue(result.contains("未保存"));
            assertFalse(result.contains("Private"));
        }
        assertFalse(Files.exists(paper.resolve("research/texdesk")));
        assertEquals(before, head());
    }

    @Test
    void tamperedEvidenceIsNeverShownAsTheSavedSource() throws Exception {
        draft();
        String file = receipt(save(1, form(1, TEX)));
        String before = head();
        Files.writeString(paper.resolve(file), "private altered content");
        String report = show(1);
        assertTrue(report.contains("无法核对"));
        assertFalse(report.contains(home.toString()));
        assertFalse(report.contains("private"));
        assertThrows(IOException.class, () -> TexDesk.template(notebook, id, 1, home, profile));
        assertEquals(before, head());
    }

    @Test
    void noEditionAndImportedPdfExplainWhySourceIsUnavailable() throws Exception {
        start();
        assertTrue(show(0).contains("请先"));
        assertThrows(IOException.class, () -> TexDesk.template(notebook, id, 1, home, profile));
        var imported = notebook.importPdf(Files.write(home.resolve("Example.pdf"), PaperPdf.draft("Title", "Body")));
        id = imported.id();
        paper = imported.directory();
        String before = head();
        assertTrue(show(1).contains("导入的 PDF"));
        assertThrows(IOException.class, () -> TexDesk.template(notebook, id, 1, home, profile));
        assertEquals(before, head());
    }
}
