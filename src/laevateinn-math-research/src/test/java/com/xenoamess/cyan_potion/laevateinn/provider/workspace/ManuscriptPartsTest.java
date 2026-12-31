package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.LocalReproduction;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ManuscriptPartsTest {
    @Test void unfinishedOrPrivatePartsNeverReplaceTheSavedRootAndCanBeRepaired(@TempDir Path root)
            throws Exception {
        try (var work = PaperWorkspace.initialize(root, "Write.", "", () -> true,
                command -> fail("No shell required"), () -> {})) {
            String template = "\\input{section}\n\\include{proof.tex}\n";
            work.restoreManuscript(template);
            Path part = Files.writeString(root.resolve("manuscript/section.tex"), "\\section{Statement}\nA claim.");
            assertEquals(template, work.manuscript().orElseThrow());
            Path proof = Files.writeString(root.resolve("manuscript/proof.tex"), "private@example.invalid");
            assertEquals(template, work.manuscript().orElseThrow());
            assertThrows(IOException.class, () -> ArticleSource.write("A claim", template));
            Files.writeString(proof, "\\section{Proof}\nBy expansion, $(x+1)^2=x^2+2x+1$.");
            String snapshot = work.manuscript().orElseThrow();
            assertEquals("# Statement\nA claim.\n# Proof\nBy expansion, $(x+1)^2=x^2+2x+1$.\n", snapshot);
            assertEquals(template, Files.readString(root.resolve("manuscript/main.tex")));
            String source = ArticleSource.write("A claim", snapshot);
            Files.delete(part);
            Files.delete(proof);
            assertEquals(snapshot, ArticleSource.read(source).orElseThrow().body());
        }
    }

    @Test void verifiedEditionCanBeRebuiltWithoutTheAuthorProject(@TempDir Path temp) throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        Path root = Files.createDirectory(temp.resolve("project"));
        String snapshot;
        try (var work = PaperWorkspace.initialize(root, "Write.", "", () -> true,
                command -> fail("No shell required"), () -> {})) {
            work.restoreManuscript("""
                    \\documentclass{article}
                    \\begin{document}
                    \\input{chapters/identity}
                    \\include{proof.tex}
                    \\end{document}
                    """);
            Path chapters = Files.createDirectory(root.resolve("manuscript/chapters"));
            Files.writeString(chapters.resolve("identity.tex"), "\\section{Theorem}\nFor real $x$, $(x+1)^2=x^2+2x+1$.");
            Files.writeString(root.resolve("manuscript/proof.tex"), "\\section{Proof}\nExpand the product.");
            snapshot = work.manuscript().orElseThrow();
        }
        Files.move(root, temp.resolve("offline"));
        Path game = Path.of(".");
        var book = new Notebook(game, temp.resolve("profile"), temp.resolve("collection"));
        String id = book.start(book.topics().add("Expansion", "What is the square?").id(), "stable").id();
        book.saveArticle(id, 0, "Expansion of a square", snapshot);
        assertTrue(book.articleBuildVerified(id, 1));
        String archived = book.store().readVersion(id, 1);
        assertFalse(archived.contains("chapters/identity"));
        assertEquals(snapshot, ArticleSource.read(archived).orElseThrow().body());
        Path zip = temp.resolve("portable.zip");
        LocalReproduction.export(book, id, game, LocalReproduction.preview(book, id, 1, game), zip);
        String report = LocalReproduction.verify(game, zip, LocalReproduction.archiveDigest(zip));
        assertTrue(report.contains("1 页在 96 DPI 下渲染一致"), report);
    }
}
