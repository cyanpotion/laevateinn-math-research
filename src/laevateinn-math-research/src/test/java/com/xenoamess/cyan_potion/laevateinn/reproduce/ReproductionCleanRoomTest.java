package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(120)
class ReproductionCleanRoomTest {
    private static final String TITLE = "A \\$12 example";
    private static final String BODY = "For $x=1$, the total is \\$20.";
    private static final String INPUT = "\"\\DeclareTextSymbol{\\textdollar}{OT1}{36}\\input{main.tex}\"";
    private static final String MIKTEX_OPTIONS = "--miktex-disable-maintenance --miktex-disable-diagnose ";
    @TempDir Path root;

    @Test void manualCommandsUseTheCompilersFontWithoutEditingTheReviewedSource() throws Exception {
        Path archive = pack("costs.zip", TITLE, BODY);
        String instructions = new String(entry(archive, "README.md"), UTF_8);
        assertEquals(List.of(
                "pdflatex " + MIKTEX_OPTIONS + "--disable-installer --disable-write18 --dont-parse-first-line "
                        + "-halt-on-error -interaction=nonstopmode " + INPUT,
                "pdflatex -no-shell-escape -no-parse-first-line -halt-on-error -interaction=nonstopmode " + INPUT),
                instructions.lines().map(String::strip).filter(line -> line.startsWith("pdflatex ")).toList());
        assertArrayEquals(ArticleSource.write(TITLE, BODY).getBytes(UTF_8), entry(archive, "paper/main.tex"));
        assertEquals(new Notebook.Draft(TITLE, BODY), RebuiltZip.read(archive, RebuiltZip.fileDigest(archive)).draft);
    }

    @Test void legacyCurrencyInstructionsAreRecognizedButAnArbitraryRehashedReadmeIsRejected() throws Exception {
        Path ordinary = pack("ordinary.zip", "Counting edges", "A path on $n$ vertices has $n-1$ edges.");
        String plain = new String(entry(ordinary, "README.md"), UTF_8);
        assertTrue(plain.contains("pdflatex " + MIKTEX_OPTIONS + "--disable-installer"));
        byte[] legacy = plain.replace(MIKTEX_OPTIONS, "").getBytes(UTF_8);
        // Exact schema 2 instructions from before the font override was documented.
        assertEquals("00132df1fc62231d46829d1fdb719fc4895f5e418d271facc6ba16fd624ba5d4", RebuiltZip.digest(legacy));
        Path current = pack("currency.zip", TITLE, BODY);
        byte[] earlier = new String(entry(current, "README.md"), UTF_8).replace(MIKTEX_OPTIONS, "").getBytes(UTF_8);
        assertEquals("e868140650dbc2983b2036f2bab74c07c6429239498b02891557557ae6773f0d", RebuiltZip.digest(earlier));
        Path currency = withReadme(current, "earlier.zip", earlier);
        assertEquals(new Notebook.Draft(TITLE, BODY), RebuiltZip.read(currency, RebuiltZip.fileDigest(currency)).draft);
        Path mixed = withReadme(ordinary, "mixed.zip", earlier);
        String mixedDigest = RebuiltZip.fileDigest(mixed);
        assertThrows(IOException.class, () -> RebuiltZip.read(mixed, mixedDigest));
        Path previous = withReadme(current, "previous.zip", legacy);
        assertEquals(new Notebook.Draft(TITLE, BODY), RebuiltZip.read(previous, RebuiltZip.fileDigest(previous)).draft);
        Path edited = withReadme(current, "edited.zip", (new String(legacy, UTF_8) + "Extra line\n").getBytes(UTF_8));
        String digest = RebuiltZip.fileDigest(edited);
        assertThrows(IOException.class, () -> RebuiltZip.read(edited, digest));
    }

    @Test void recipientWithOnlyThePublicRulesCanRebuildEveryPageOfTheReceivedEdition() throws Exception {
        assumeTrue(TexCompiler.available());
        Path game = Path.of(".");
        Path sender = Files.createDirectory(root.resolve("sender"));
        var book = new Notebook(game, sender.resolve("profile"), sender.resolve("collection"));
        String id = book.start(book.topics().add("Private notes", "How much?").id(), "stable").id();
        String body = "The path has $n$ vertices and $n-1$ edges.\n\n".repeat(50) + BODY;
        book.saveDraft(id, TITLE, body);
        Path zip = sender.resolve("article.zip");
        String report = LocalReproduction.export(book, id, game, LocalReproduction.preview(book, id, 1, game), zip);
        String digest = LocalReproduction.archiveDigest(zip);
        assertTrue(report.contains(digest));

        Path recipient = Files.createDirectory(root.resolve("独立 副本"));
        Path archive = Files.copy(zip, recipient.resolve("已收到 版本.zip"));
        Files.move(sender, root.resolve("offline"));
        Path bundled = game.resolve("math_research_public");
        var rules = new RuleLoader(bundled).snapshot("reproduction", RuleLoader.Role.COORDINATOR);
        for (String name : rules.paths()) {
            Path copy = recipient.resolve("math_research_public").resolve(name);
            Files.createDirectories(copy.getParent());
            Files.copy(bundled.resolve(name), copy);
        }
        int pages = PaperPdf.preview(entry(archive, "paper/main.pdf"), 0, 128).pageCount();
        assertTrue(pages > 1);
        String verification = LocalReproduction.verify(recipient, archive, digest);
        assertTrue(verification.contains(pages + " 页在 96 DPI 下渲染一致"), verification);
        assertTrue(verification.contains("随附公共复现规范摘要一致"), verification);
        assertEquals(digest, LocalReproduction.archiveDigest(archive));
        try (var files = Files.list(recipient)) {
            assertEquals(List.of("math_research_public", "已收到 版本.zip"),
                    files.map(file -> file.getFileName().toString()).sorted().toList());
        }
    }

    private Path pack(String name, String title, String body) throws IOException {
        Path out = root.resolve(name);
        new RebuiltZip(1, "a".repeat(64), "MiKTeX-pdflatex", new Notebook.Draft(title, body),
                "%PDF-1.4".getBytes(UTF_8)).write(Files.newOutputStream(out));
        return out;
    }

    private static byte[] entry(Path archive, String name) throws IOException {
        try (var zip = new ZipFile(archive.toFile(), UTF_8)) {
            return zip.getInputStream(zip.getEntry(name)).readAllBytes();
        }
    }

    private Path withReadme(Path original, String name, byte[] readme) throws IOException {
        Path out = root.resolve(name);
        var json = new JsonMapper();
        var manifest = json.readTree(entry(original, "manifest.json"));
        var description = SnapshotZip.describe("README.md", "text/markdown", readme);
        ((ArrayNode) manifest.get("files")).set(0, json.valueToTree(description));
        try (var zip = new ZipOutputStream(Files.newOutputStream(out), UTF_8)) {
            SnapshotZip.put(zip, "manifest.json", json.writeValueAsBytes(manifest));
            SnapshotZip.put(zip, "README.md", readme);
            for (String file : List.of("paper/main.tex", "paper/main.pdf")) {
                SnapshotZip.put(zip, file, entry(original, file));
            }
        }
        return out;
    }
}
