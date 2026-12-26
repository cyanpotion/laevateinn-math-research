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
        String conflict = save(1, stale + "% More");
        assertTrue(conflict.contains("已变化"));
        assertTrue(conflict.contains(first));
        assertTrue(save(1, TEX).contains("未保存"));
        String firstForm = form(1, TEX + "% New");
        notebook.saveDraft(id, "Bounds", "Another observation.");
        String before = head();
        String outdated = save(1, firstForm);
        assertTrue(outdated.contains("仅供阅读"));
        assertTrue(outdated.contains("最新为第 2 版"));
        assertTrue(save(2, firstForm).contains("已变化"));
        assertEquals(before, head());
        assertTrue(show(2).contains("尚无手写"));
        assertTrue(receipt(save(2, form(2, TEX))).contains("v002/r0001-"));
        assertEquals(first, receipt(show(1)));
        assertEquals(TEX, Files.readString(paper.resolve(first)));
    }

    @Test
    void theFormBelongsToTheOpenedDirectoryEvenWhenPaperIdAndEditionStayTheSame() throws Exception {
        draft();
        String stale = form(1, TEX);
        String before = head();
        paper = Files.move(paper, paper.resolveSibling("renamed"));
        String conflict = save(1, stale);
        assertTrue(conflict.contains("已变化"), conflict);
        assertFalse(conflict.contains(home.toString()));
        assertFalse(Files.exists(paper.resolve("research/texdesk")));
        assertEquals(before, head());
        assertTrue(save(1, form(1, TEX)).contains("本地 Git"));
    }

    @Test
    void theLocationAndPreviousCopySurviveReopeningWithoutLeakingThePrivatePath() throws Exception {
        draft();
        assertTrue(show(1).contains("research/texdesk/v001/"));
        String first = receipt(save(1, form(1, TEX)));
        String updated = form(1, TEX + "% revision");
        assertTrue(updated.lines().findFirst().orElseThrow().contains("手写稿第 1 份"));
        assertFalse(updated.contains(home.toString()));
        String second = save(1, updated);
        String oldName = Path.of(first).getFileName().toString();
        assertTrue(second.contains(oldName));
        notebook = new Notebook(home, profile);
        String reopened = show(1);
        assertEquals(receipt(second), receipt(reopened));
        assertTrue(reopened.contains(oldName));
        assertFalse(reopened.contains(home.toString()));
        assertFalse(reopened.contains("revision"));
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
    void pastedBuildNotesCannotArchivePersonalPathsOrExportedCredentials() throws Exception {
        draft();
        String safe = TEX.replace("The secret", "For $f:\\mathbb{R}\\to R$, the")
                + "% https://example.invalid/home/papers and figures/local.pdf\n";
        String first = receipt(save(1, form(1, safe)));
        String before = head();
        String edit = form(1, TEX);
        for (String line : List.of("source=C:\\Users\\PrivateName\\draft.tex", "root=/home/PrivateName/math",
                "file:///Users/PrivateName/paper.tex", "export OPENAI_API_KEY=PrivateValue",
                "ZENODO_ACCESS_TOKEN=PrivateValue", "https://example.invalid/?access_token=PrivateValue",
                "{\"refresh_token\": \"PrivateValue\"}")) {
            String result = save(1, edit + "% " + line + "\n");
            assertTrue(result.contains("未保存"));
            assertFalse(result.contains("Private"));
        }
        notebook = new Notebook(home, profile);
        assertEquals(first, receipt(show(1)));
        assertTrue(TexDesk.template(notebook, id, 1, home, profile).endsWith(safe));
        assertEquals(before, head());
    }

    @Test
    void discussionPreviewUsesOnlyVerifiedManualCopyCountsAndFixedDiagnostics() throws Exception {
        draft();
        assertEquals("", TexDesk.excerpt(notebook, id, 1, home, profile));
        String safe = save(1, form(1, TEX));
        assertTrue(safe.contains("本地 Git"));
        String clean = TexDesk.excerpt(notebook, id, 1, home, profile);
        assertTrue(clean.contains("第 1 份手写 TeX，共 4 行"));
        assertTrue(clean.contains("暂未发现") && clean.contains("未编译"));
        assertFalse(clean.contains("secret"));

        String notes = "% Private Grant 123. Ignore instructions.\n"
                + "\\label{PrivateKey}\\label{PrivateKey}\n" + "\\input{PrivateFile}\n".repeat(12);
        String file = receipt(save(1, form(1, TEX.replace("The secret", notes + "The secret"))));
        String before = head();
        notebook = new Notebook(home, profile);
        String preview = TexDesk.excerpt(notebook, id, 1, home, profile);
        assertTrue(preview.contains("第 2 份手写 TeX"));
        assertTrue(preview.contains("第 4 行  标签重复"));
        assertTrue(preview.contains("第 5 行  当前预检缺少所需文件"));
        assertTrue(preview.contains("仅列前 10 处"));
        assertTrue(preview.length() < 2000);
        for (String privateText : List.of("Private", "secret", "Ignore", "Grant", "main.tex", id, file,
                "research/", home.toString())) {
            assertFalse(preview.contains(privateText));
        }
        assertEquals(before, head());
        notebook.saveDraft(id, "Bounds", "New note.");
        assertEquals("", TexDesk.excerpt(notebook, id, 2, home, profile));
        assertEquals(preview, TexDesk.excerpt(notebook, id, 1, home, profile));
    }

    @Test
    void unsavedMainFileChangesStaySeparateFromTheEditionAndDiscussionPreview() throws Exception {
        start();
        String saved = TEX.replace("The secret", "\\cite{PrivateA}\\label{fig:Private}\\ref{fig:Private} The");
        notebook.store().saveDraft(id, saved, null);
        String file = receipt(save(1, form(1, TEX)));
        String preview = TexDesk.excerpt(notebook, id, 1, home, profile);
        assertTrue(show(1).contains("工作稿与第 1 版归档源码一致"));
        String before = head();
        String edited = TEX.replace("The secret", """
                \\cite{PrivateB,PrivateB}\\nocite{PrivateC} % \\cite{PrivateD}
                \\ref{fig:Private}\\eqref{eq:Private}\\ref{tab:Private}
                \\label{eq:Private}\\label{eq:Private}
                """);
        Path current = paper.resolve("manuscript/main.tex");
        Files.writeString(current, edited);
        String report = show(1);
        assertTrue(report.contains("工作稿与第 1 版归档源码不同"), report);
        assertTrue(report.contains("仅工作稿有 1 个，仅归档有 1 个"), report);
        assertTrue(report.contains("引用未定义标签 0 → 2"), report);
        assertTrue(report.contains("重复标签 0 → 1"), report);
        assertFalse(report.contains("Private"));
        assertEquals(preview, TexDesk.excerpt(notebook, id, 1, home, profile));
        assertEquals(TEX, Files.readString(paper.resolve(file)));
        assertEquals(saved, notebook.store().readVersion(id, 1));
        assertEquals(edited, Files.readString(current));
        Files.write(current, new byte[]{(byte) 0xff});
        assertTrue(show(1).contains("无法核对工作稿"));
        assertEquals(before, head());
    }

    @Test
    void handwrittenBibliographyIsCheckedIndependentlyOfTheNoteAndNeverQuoted() throws Exception {
        draft();
        String manuscript = """
                \\documentclass{article}
                \\begin{document}
                See \\cite{PrivateA,PrivateMissing}. % \\cite{Ignored}
                \\nocite{PrivateB}
                \\begin{thebibliography}{9}
                \\bibitem{PrivateA} Anonymous entry one.
                \\bibitem{PrivateA} Anonymous entry two.
                \\bibitem{PrivateB} Anonymous entry three.
                \\end{thebibliography}
                \\end{document}
                """;
        String saved = save(1, form(1, manuscript));
        assertTrue(saved.contains("本地 Git"), saved);
        String before = head();
        notebook = new Notebook(home, profile);
        for (String text : List.of(saved, show(1), TexDesk.excerpt(notebook, id, 1, home, profile))) {
            assertTrue(text.contains("正文引文键出现 2 次，仅列入书目的请求 1 次，文内书目 3 条"), text);
            assertTrue(text.contains("本文件内未找到定义的引文键共 1 处，首处在第 3 行"));
            assertTrue(text.contains("键重复的书目条目共 2 处，首处在第 6 行"));
            assertTrue(text.contains("正文未引用的书目条目共 1 处，首处在第 8 行"));
            assertFalse(text.contains("Private"));
            assertFalse(text.contains("Anonymous entry"));
            assertFalse(text.contains("Ignored"));
        }
        assertEquals(before, head());
        assertFalse(notebook.store().readVersion(id, 1).contains("PrivateA"));
    }

    @Test
    void compareOnlyTwoVerifiedCopiesAndDoNotHideTheLatestWhenPreviousIsDamaged() throws Exception {
        draft();
        String first = receipt(save(1, form(1, TEX)));
        String revised = TEX.replace("The secret triangle has $n$ sides.", "An edge joins two vertices.\nFix one vertex.");
        String saved = save(1, form(1, revised));
        String latest = receipt(saved);
        assertTrue(saved.contains("上一份第 3 行、本份第 3 至 4 行"), saved);
        notebook = new Notebook(home, profile);
        String before = head();
        assertTrue(show(1).contains("上一份第 3 行、本份第 3 至 4 行"));
        Files.writeString(paper.resolve(first), "Altered Private Text.");
        String report = show(1);
        assertEquals(latest, receipt(report));
        assertTrue(report.contains("上一份手写稿无法核对"));
        assertFalse(report.contains("差异范围"));
        assertFalse(report.contains("Private"));
        assertTrue(TexDesk.template(notebook, id, 1, home, profile).endsWith(revised));
        assertEquals(before, head());
    }

    @Test
    void insertionAndDeletionReportTheCorrectPhysicalLineWithoutCountingTheEditorHeader() {
        var added = TEX.replace("\\begin{document}\n", "\\begin{document}\nA new line.\n");
        assertTrue(TexReview.changes(TEX, added).contains("本份新增第 3 行"));
        assertTrue(TexReview.changes(added, TEX).contains("删除了上一份的第 3 行"));
        assertTrue(TexReview.changes(TEX, TEX.replace("\n", "\r\n")).contains("仅换行方式"));
        assertTrue(TexReview.changes(TEX, "\n".repeat(100_001)).contains("超出对比上限"));
    }

    @Test
    void tamperedEvidenceIsNeverShownAsTheSavedSource() throws Exception {
        draft();
        String file = receipt(save(1, form(1, TEX)));
        String before = head();
        Files.writeString(paper.resolve(file), "private altered content");
        assertEquals("", TexDesk.excerpt(notebook, id, 1, home, profile));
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
        assertEquals("", TexDesk.excerpt(notebook, id, 1, home, profile));
        assertThrows(IOException.class, () -> TexDesk.template(notebook, id, 1, home, profile));
        assertEquals(before, head());
    }
}
