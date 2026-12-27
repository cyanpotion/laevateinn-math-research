package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(120)
final class LocalReproductionTest {
    private static final Path HOME = Path.of(".");
    private static final String TITLE = "Incidences in finite paths";
    private static final String BODY = """
            # Abstract
            We count the incidences of a finite path.

            # Main theorem
            A path on $n$ vertices has degree sum $2(n-1)$.

            Proof. Each consecutive pair contributes one incidence at each endpoint.
            """.strip();
    @TempDir Path temp;

    private Notebook book() throws IOException {
        return new Notebook(HOME, temp.resolve("profile"), temp.resolve("collection"));
    }

    private static String start(Notebook book) throws IOException {
        return book.start(book.topics().add("Unpublished question", "How many edges?").id(), "stable").id();
    }

    private RuleSelection choosePrivate() throws IOException {
        var root = Files.createDirectory(temp.resolve("synthetic-library"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"optional":{"reproduction":["MEMORY.md","analysis/review_topics.py"]}}
                """);
        Files.writeString(root.resolve("MEMORY.md"), "Omitted line\nCompare synthetic evidence.");
        Files.createDirectory(root.resolve("analysis"));
        Files.writeString(root.resolve("analysis/review_topics.py"), "raise Exception('Synthetic script')");
        var selection = new RuleSelection(HOME, temp.resolve("profile"));
        selection.choosePrivate(root);
        return selection;
    }

    @Test void selectingOrRevokingPrivateExcerptsInvalidatesTheLocalBuildConsent() throws Exception {
        Notebook book = book();
        String id = start(book);
        book.saveDraft(id, TITLE, BODY);
        var builtin = LocalReproduction.preview(book, id, 1, HOME);
        var selection = choosePrivate();
        var missing = assertThrows(LocalReproduction.Notice.class, () -> LocalReproduction.preview(book, id, 1, HOME));
        assertFalse(missing.getMessage().contains("MEMORY.md"));
        selection.approve(selection.preview("MEMORY.md", "2"));
        var target = temp.resolve("output.zip");
        assertThrows(LocalReproduction.Notice.class, () -> LocalReproduction.export(book, id, HOME, builtin, target));
        var approved = LocalReproduction.preview(book, id, 1, HOME);
        selection.revoke("MEMORY.md");
        selection.approve(selection.preview("MEMORY.md", "2"));
        assertThrows(LocalReproduction.Notice.class, () -> LocalReproduction.export(book, id, HOME, approved, target));
        assertFalse(Files.exists(target));
    }

    @Test void portableRebuildUsesOnlyTheBundledPolicyAndNoPrivateSourceData() throws Exception {
        assumeTrue(TexCompiler.available());
        Notebook book = book();
        String id = start(book);
        book.saveDraft(id, TITLE, BODY);
        var selection = choosePrivate();
        selection.approve(selection.preview("MEMORY.md", "2"));
        var approved = LocalReproduction.preview(book, id, 1, HOME);
        var local = book.rules().snapshot("reproduction", RuleLoader.Role.COORDINATOR);
        var bundled = new RuleLoader(HOME.resolve("math_research_public"))
                .snapshot("reproduction", RuleLoader.Role.COORDINATOR);
        assertEquals(local.digest(), approved.selectedRulesSha256());
        assertNotEquals(bundled.digest(), local.digest());
        var target = temp.resolve("portable.zip");
        String report = LocalReproduction.export(book, id, HOME, approved, target);
        try (var zip = new ZipFile(target.toFile(), UTF_8)) {
            var json = new JsonMapper().readTree(zip.getInputStream(zip.getEntry("manifest.json")));
            assertEquals(bundled.digest(), json.path("rulesSha256").asText());
            for (var entry : zip.stream().toList()) {
                String content = new String(zip.getInputStream(entry).readAllBytes(), UTF_8);
                for (String hidden : List.of("Omitted line", "Compare synthetic evidence.", "Synthetic script",
                        "synthetic-library", "review_topics.py", local.digest(), approved.selectionRevision())) {
                    assertFalse(content.contains(hidden) || report.contains(hidden));
                }
                for (String hash : local.hashes().values()) assertFalse(content.contains(hash));
            }
        }
        selection.revoke("MEMORY.md");
        assertTrue(LocalReproduction.verify(HOME, target, LocalReproduction.archiveDigest(target))
                .contains("随附公共复现规范摘要一致"));
    }

    @Test void replaysTheSelectedArchivedBuildAfterRelocationWithoutAnOriginalWorkspace() throws Exception {
        assumeTrue(TexCompiler.available());
        Notebook book = book();
        String id = start(book);
        book.saveArticle(id, 0, TITLE, BODY);
        book.saveDraft(id, "Private revision", "This text must never be exported.");
        var snapshot = book.store().readVersion(id, 1);
        byte[] original = book.store().readPdf(id, 1, 32 << 20);
        var checkpoint = book.run(id);
        var preview = LocalReproduction.preview(book, id, 1, HOME);
        assertTrue(preview.compiled());
        assertFalse(preview.toString().contains(TITLE));
        assertEquals(preview.draft(), ArticleSource.read(snapshot).orElseThrow());
        assertTrue(ArticleSource.read(snapshot.replace("article}", "report}")).isEmpty());
        Path target = Files.createDirectory(temp.resolve("英文 稿件")).resolve("匿名复现.zip");
        String report = LocalReproduction.export(book, id, HOME, preview, target);
        assertTrue(report.contains("已与存档 PDF 逐页比对"));
        assertTrue(report.contains("1 页在 96 DPI 下渲染一致"));
        assertTrue(report.contains("未执行实验"));
        String hash = LocalReproduction.archiveDigest(target);
        assertTrue(report.contains(hash));
        assertFalse(report.contains(id));
        assertFalse(report.contains(temp.toString()));
        assertEquals(snapshot, book.store().readVersion(id, 1));
        assertArrayEquals(original, book.store().readPdf(id, 1, 32 << 20));
        assertEquals(checkpoint, book.run(id));
        assertEquals(2, book.store().open(id).versions().size());
        assertThrows(IOException.class, () -> LocalReproduction.export(book, id, HOME, preview, target));
        assertEquals(hash, LocalReproduction.archiveDigest(target));
        try (var zip = new ZipFile(target.toFile(), UTF_8)) {
            assertEquals(List.of("manifest.json", "README.md", "paper/main.tex", "paper/main.pdf"),
                    zip.stream().map(e -> e.getName()).toList());
            var json = new JsonMapper().readTree(zip.getInputStream(zip.getEntry("manifest.json")));
            assertEquals(2, json.path("schema").intValue());
            assertEquals(1, json.path("edition").intValue());
            assertFalse(json.has("paperId"));
            assertEquals(preview.sourceSha256(), json.at("/files/1/sha256").asText());
            assertEquals(snapshot, new String(zip.getInputStream(zip.getEntry("paper/main.tex")).readAllBytes(), UTF_8));
            for (var entry : zip.stream().toList()) {
                String content = new String(zip.getInputStream(entry).readAllBytes(), UTF_8);
                for (String hidden : Set.of(id, temp.toString(), "Private revision", "Unpublished question",
                        ".git/", "This text must never be exported.")) assertFalse(content.contains(hidden));
            }
        }
        Path moved = Files.copy(target, Files.createDirectory(temp.resolve("另一 工作区")).resolve("portable.zip"));
        Files.move(temp.resolve("collection"), temp.resolve("disconnected"));
        assertTrue(LocalReproduction.verify(HOME, moved, hash).contains("96 DPI 下渲染一致"));
        assertThrows(IOException.class, () -> LocalReproduction.verify(HOME, moved, "0".repeat(64)));
        Files.writeString(moved, "trailing", java.nio.file.StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> LocalReproduction.verify(HOME, moved, LocalReproduction.archiveDigest(moved)));
    }

    @Test void declinesPrivateMaterialAndUnsafeInputBeforeWritingOrInvokingTheCompiler() throws Exception {
        Notebook book = book();
        String id = start(book);
        for (String unsafe : List.of("author: Anonymous Tester", "ORCID 0000-0000-0000-0001",
                "private@synthetic.invalid", "api_key=" + "x".repeat(28), "/home/internal/paper",
                "See https://example.org/notes?token=value", "\\input{foreign}", "\\write18{echo FAIL}",
                "Assistant: a private conversation", "C:\\private\\notes")) {
            var paper = book.saveDraft(id, TITLE, BODY + "\n" + unsafe);
            var failure = assertThrows(LocalReproduction.Notice.class, () ->
                    LocalReproduction.preview(book, id, paper.versions().size(), HOME));
            assertFalse(failure.getMessage().contains(unsafe));
        }
        book.saveDraft(id, TITLE, BODY);
        int n = book.store().open(id).versions().size();
        assertThrows(LocalReproduction.Notice.class, () -> LocalReproduction.preview(book, id, n, temp));
        var preview = LocalReproduction.preview(book, id, n, HOME);
        assertFalse(preview.compiled());
        var target = temp.resolve("collection/output.zip");
        assertThrows(IOException.class, () -> LocalReproduction.export(book, id, HOME, preview, target));
        assertFalse(Files.exists(target));
        Files.writeString(book.store().open(id).versions().getLast().source(), "replacement");
        assertThrows(IOException.class, () -> LocalReproduction.export(book, id, HOME, preview, temp.resolve("out.zip")));
        assertFalse(Files.exists(temp.resolve("out.zip")));
    }

    @Test void rejectsAlternateEntryNamesScriptsAndChangedTexEvenWithANewWholeArchiveDigest() throws Exception {
        String canonical = ArticleSource.write(TITLE, BODY);
        for (String name : List.of("../outside.tex", "paper/../main.tex", "paper/run.ps1", "paper/main.tex")) {
            Path file = temp.resolve("candidate.zip");
            try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
                SnapshotZip.put(zip, "manifest.json", "{}".getBytes(UTF_8));
                SnapshotZip.put(zip, "README.md", "notes".getBytes(UTF_8));
                SnapshotZip.put(zip, name, (canonical + "\\input{external}\n").getBytes(UTF_8));
                SnapshotZip.put(zip, "paper/main.pdf", "%PDF-1.4".getBytes(UTF_8));
            }
            String hash = LocalReproduction.archiveDigest(file);
            assertThrows(IOException.class, () -> LocalReproduction.verify(HOME, file, hash));
            assertFalse(Files.exists(temp.resolve("outside.tex")));
            assertFalse(Files.exists(temp.resolve("paper")));
            assertEquals(hash, LocalReproduction.archiveDigest(file));
        }
    }

    @Test void aMatchingManifestIsInsufficientIfTheCompiledPageDiffers() throws Exception {
        assumeTrue(TexCompiler.available());
        var draft = new Notebook.Draft(TITLE, BODY);
        var original = TexCompiler.compile(TITLE, BODY, ArticleSource.write(TITLE, BODY));
        var edited = new Notebook.Draft(TITLE, BODY.replace("one incidence", "one contribution"));
        assertNotEquals(draft, edited);
        var archive = new RebuiltZip(1, "f".repeat(64), "MiKTeX-pdflatex", edited, original.pdf());
        Path file = temp.resolve("mismatch.zip");
        archive.write(Files.newOutputStream(file));
        String hash = LocalReproduction.archiveDigest(file);
        var failure = assertThrows(LocalReproduction.Notice.class, () -> LocalReproduction.verify(HOME, file, hash));
        assertTrue(failure.getMessage().contains("第 1 页"));
    }
}
