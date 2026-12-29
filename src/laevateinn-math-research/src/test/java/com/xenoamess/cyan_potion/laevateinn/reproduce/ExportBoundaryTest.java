package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ExportBoundaryTest {
    @TempDir Path home;

    @Test void layoutBreaksCannotHideSensitiveTextWithinAWebAddress() throws Exception {
        String base = "See https://example.org/";
        String secret = "x".repeat(40);
        for (String suffix : List.of("notes?access_token=" + secret, "sk-" + secret, "notes?api\\_key=" + secret)) {
            String source = ArticleSource.write("Paths", base + suffix);
            assertFalse(source.contains(secret));
            var failure = assertThrows(IOException.class,
                    () -> ExportChecks.disclosure(Map.of(Material.SOURCE, source.getBytes(UTF_8))));
            assertFalse(failure.getMessage().contains(secret));
        }
        var safe = ArticleSource.write("Paths", base + "~reader/part_a.pdf");
        assertEquals(ReproductionBundle.DISCLOSURE, ExportChecks.disclosure(Map.of(Material.SOURCE, safe.getBytes(UTF_8))));
        var location = ArticleSource.write("Paths", base + "notes?path=/users/synthetic/data");
        assertTrue(ExportChecks.disclosure(Map.of(Material.SOURCE, location.getBytes(UTF_8))).contains("源码含疑似本机路径"));
        var identity = ArticleSource.write("Paths", base + "reader@example.org");
        assertTrue(ExportChecks.disclosure(Map.of(Material.SOURCE, identity.getBytes(UTF_8))).contains("源码含疑似身份"));
    }

    @Test void anonymousArticlesMayUseCompleteFunctionMappingsButNeverHideLocalPaths() throws IOException {
        String formula = "Consider $f:\\mathbb{R}\\to\\mathbb{R}$ and $T:\\mathcal{H}\\rightarrow X$.";
        byte[] article = ArticleSource.write("Linear maps", formula).getBytes(UTF_8);
        assertEquals(ReproductionBundle.DISCLOSURE, ExportChecks.disclosure(Map.of(Material.SOURCE, article)));

        assertEquals(ReproductionBundle.DISCLOSURE,
                ExportChecks.disclosure(Map.of(Material.SOURCE, formula.getBytes(UTF_8))));
        for (String path : List.of("F:/private/notes", "/home/synthetic/file", "\\\\test\\share\\file",
                "file:///tmp/local", "%USERPROFILE%\\folder", "\\$C:\\mathbb{R}\\to\\mathbb{R}$",
                "$C:\\mathbb{R}\\to\\mathbb{R}$.pdf", "$C:\\mathbb{R}\\to\\mathbb{R}$\\draft",
                "$f:\\private\\notes$", "C:\\mathbb{R}\\draft", "C:\\mathbb{R}\\to\\mathbb{R}",
                "C:\\mathbb{R}\\to\\mathbb{R}.pdf", "C:\\mathbb{R}\\to\\mathbb{R}\\draft")) {
            byte[] source = (formula + "\n% " + path).getBytes(UTF_8);
            String warning = ExportChecks.disclosure(Map.of(Material.SOURCE, source));
            assertTrue(warning.contains("源码含疑似本机路径"));
            assertFalse(warning.contains(path));
        }
        byte[] pdf = PaperPdf.draft("Locations", "C:\\mathbb{R}\\to\\mathbb{R}");
        assertTrue(ExportChecks.disclosure(Map.of(Material.PDF, pdf)).contains("PDF 第 1 页含疑似本机路径"));
    }

    @Test void sharedFoldersAndLocalEnvironmentPathsAreNeverQuotedOrRebuilt() throws IOException {
        var game = Path.of(".");
        var book = new Notebook(game, home.resolve("profile"), home.resolve("collection"));
        var id = book.start(book.topics().add("Paths", "How many edges?").id(), "stable").id();
        String publicLink = "Data at https://example.org/graphs/paths.csv";
        book.saveDraft(id, "Graph paths", publicLink);
        assertDoesNotThrow(() -> LocalReproduction.preview(book, id, 1, game));
        for (String path : List.of("//lab-nas/private-fixture/data.csv", "%LocalAppData%/private-fixture/data.csv")) {
            String body = "Data at " + path;
            int edition = book.saveDraft(id, "Graph paths", body).versions().size();
            var failure = assertThrows(LocalReproduction.Notice.class,
                    () -> LocalReproduction.preview(book, id, edition, game));
            assertTrue(failure.getMessage().contains("本机路径"));
            assertFalse(failure.getMessage().contains("private-fixture"));
            String warning = ExportChecks.disclosure(Map.of(
                    Material.SOURCE, ArticleSource.write("Graph paths", body).getBytes(UTF_8),
                    Material.PDF, PaperPdf.draft("Graph paths", body)));
            assertTrue(warning.contains("源码含疑似本机路径"), warning);
            assertTrue(warning.contains("PDF 第 1 页含疑似本机路径"), warning);
            assertFalse(warning.contains("private-fixture"));
        }
    }

    @Test void unicodeSharesAreDistinctFromTexLineBreaks() throws IOException {
        for (String path : List.of("\\\\研究室\\资料\\notes.csv", "//研究室/资料/notes.csv")) {
            String warning = ExportChecks.disclosure(Map.of(Material.SOURCE, ("% " + path).getBytes(UTF_8)));
            assertTrue(warning.contains("源码含疑似本机路径"), warning);
            assertFalse(warning.contains("研究室"));
        }
        String tex = "\\begin{align}x &= 1 \\\\x/y &= 2\\end{align}";
        assertEquals(ReproductionBundle.DISCLOSURE, ExportChecks.disclosure(Map.of(Material.SOURCE, tex.getBytes(UTF_8))));
    }

    @Test void historicalReceiptCannotBeVerifiedViaAnAliasOrParentTraversal() throws IOException {
        var materials = new EnumMap<Material, byte[]>(Material.class);
        materials.put(Material.SOURCE, "Earlier manuscript".getBytes(UTF_8));
        var original = new SnapshotZip("book", 3, materials);
        var file = home.resolve("第 3 版.zip");
        original.write(Files.newOutputStream(file));
        var copy = Files.copy(file, home.resolve("copy.zip"));
        assertEquals(original.receipt, ReproductionBundle.verify(copy));

        var alias = Files.createLink(home.resolve("alias.zip"), file);
        assertThrows(IOException.class, () -> ReproductionBundle.verify(alias));
        var traversal = Files.createDirectory(home.resolve("folder")).resolve("../copy.zip");
        assertThrows(IOException.class, () -> ReproductionBundle.verify(traversal));
        assertEquals(original.receipt, ReproductionBundle.verify(copy));
        assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(alias));
    }

    @Test void anonymousAndOriginalPackagesCannotBeSubstitutedEvenWithTheirOwnReceipts() throws IOException {
        var draft = new Notebook.Draft("Paths", "A finite path.");
        byte[] pdf = "%PDF-1.4".getBytes(UTF_8);
        var anonymous = new RebuiltZip(3, "a".repeat(64), "MiKTeX-pdflatex", draft, pdf);
        var file = home.resolve("anonymous.zip");
        anonymous.write(Files.newOutputStream(file));
        var digest = RebuiltZip.fileDigest(file);
        assertEquals(3, RebuiltZip.read(file, digest).edition);
        assertThrows(IOException.class, () -> ReproductionBundle.verify(file, digest));

        var materials = new EnumMap<Material, byte[]>(Material.class);
        materials.put(Material.SOURCE, ArticleSource.write(draft.title(), draft.body()).getBytes(UTF_8));
        materials.put(Material.PDF, pdf);
        var snapshot = new SnapshotZip("book", 3, materials);
        var older = home.resolve("snapshot.zip");
        snapshot.write(Files.newOutputStream(older));
        assertThrows(IOException.class, () -> RebuiltZip.read(older, snapshot.receipt.archiveSha256()));
    }
}
