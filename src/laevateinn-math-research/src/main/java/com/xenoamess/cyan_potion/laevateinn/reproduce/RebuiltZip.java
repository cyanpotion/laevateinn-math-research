package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Entry;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipOutputStream;

import static com.xenoamess.cyan_potion.laevateinn.reproduce.SnapshotZip.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Schema 2 accepts four exact, stored entries. No path from a ZIP ever reaches the file system. */
final class RebuiltZip {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String INSTRUCTIONS = """
            # Anonymous manuscript rebuild

            This package contains a single self-contained English article. The empty byline and
            the trailing comments are intentional. Those comments encode only the same title
            and manuscript text, for an exact round trip. Inspect the text before sharing.

            ## Rebuild

            1. Obtain the original ZIP digest separately and compare SHA-256 before opening it.
               Check the byte counts and SHA-256 values in manifest.json. A matching digest
               alone cannot establish authorship or make an untrusted document safe.
            2. Use a local MiKTeX or TeX Live installation with pdfLaTeX, article, amsmath,
               amssymb, AMS fonts, a prepared format and font map. Use an isolated environment
               without network access, package installation or private files.
            3. After reviewing the source, copy only paper/main.tex to a new empty directory.
               Run the appropriate command there once, with shell escape disabled.%1$s

               MiKTeX
               pdflatex %3$s--disable-installer --disable-write18 --dont-parse-first-line -halt-on-error -interaction=nonstopmode %2$s

               TeX Live
               pdflatex -no-shell-escape -no-parse-first-line -halt-on-error -interaction=nonstopmode %2$s

            4. Compare the resulting main.pdf with paper/main.pdf page by page. The packaged
               PDF has had compiler metadata removed. File IDs and metadata can vary.
               If output differs, check the engine, font maps, format and package versions.
               Keep the original ZIP intact to rerun the in-game verifier.

            ## Scope

            The desktop verifier regenerates the allowed source, runs the local compiler in
            a separate directory, and compares page count and page content. It runs no
            supplied script. Experiments, citations, mathematics and formal proofs remain
            unverified. No additional data, proof environment or submission materials are included.
            """;
    private static final String MIKTEX_OPTIONS = "--miktex-disable-maintenance --miktex-disable-diagnose ";
    private static final byte[] LEGACY = instructions(false, "");
    private static final byte[] LEGACY_DOLLAR = instructions(true, "");

    // Match TexCompiler's OT1 startup for literal dollars. Keep both earlier schema 2 guides readable.
    private static byte[] instructions(boolean dollar, String options) {
        String note = dollar ? "\n   Keep the quoted argument intact. It selects the same font as the packaged PDF\n"
                + "   for literal dollar signs before reading main.tex." : "";
        String input = dollar ? "\"\\DeclareTextSymbol{\\textdollar}{OT1}{36}\\input{main.tex}\"" : "main.tex";
        return INSTRUCTIONS.formatted(note, input, options).getBytes(UTF_8);
    }

    private static byte[] readme(String tex, byte[] archived) {
        // The first schema 2 guide used the plain command for all articles, even those with currency.
        if (Arrays.equals(archived, LEGACY)) return LEGACY;
        boolean dollar = tex.contains("\\$");
        if (dollar && Arrays.equals(archived, LEGACY_DOLLAR)) return LEGACY_DOLLAR;
        return instructions(dollar, MIKTEX_OPTIONS);
    }

    private record Manifest(int schema, int edition, String engine, String rulesSha256, List<Entry> files) { }

    final int edition;
    final String rules;
    final String engine;
    final Notebook.Draft draft;
    final byte[] pdf;
    private final byte[] source;
    private final byte[] readme;
    private final byte[] manifest;

    RebuiltZip(int edition, String rules, String engine, Notebook.Draft draft, byte[] pdf) throws IOException {
        this(edition, rules, engine, draft, pdf, ArticleSource.write(draft.title(), draft.body()));
    }

    RebuiltZip(int edition, String rules, String engine, Notebook.Draft draft, byte[] pdf, String archived)
            throws IOException {
        this(edition, rules, engine, draft, pdf, archived, null);
    }

    private RebuiltZip(int edition, String rules, String engine, Notebook.Draft draft, byte[] pdf,
                       String archived, byte[] archivedReadme) throws IOException {
        if (edition < 1 || !rules.matches("[a-f0-9]{64}") || !Set.of("MiKTeX-pdflatex", "TeX-Live-pdflatex").contains(engine)
                || pdf.length < 8) throw new IOException();
        this.edition = edition;
        this.rules = rules;
        this.engine = engine;
        this.draft = draft;
        this.pdf = pdf;
        String tex = ArticleSource.regenerate(draft.title(), draft.body(), archived);
        source = tex.getBytes(UTF_8);
        readme = readme(tex, archivedReadme);
        manifest = JSON.writeValueAsBytes(new Manifest(2, edition, engine, rules, List.of(
                describe("README.md", "text/markdown", readme),
                describe(Material.SOURCE.path, Material.SOURCE.type, source),
                describe(Material.PDF.path, Material.PDF.type, pdf))));
    }

    String source() {
        return new String(source, UTF_8);
    }

    void write(OutputStream output) throws IOException {
        try (var zip = new ZipOutputStream(output, UTF_8)) {
            put(zip, "manifest.json", manifest);
            put(zip, "README.md", readme);
            put(zip, Material.SOURCE.path, source);
            put(zip, Material.PDF.path, pdf);
        }
    }

    static String digest(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }

    static String fileDigest(Path file) throws IOException {
        // The confirmation dialog needs the digest, not another in-memory copy of the ZIP.
        if (RecoveryFiles.inspect(file).attributes().size() > Runtime.getRuntime().maxMemory() / 2) {
            throw new IOException("本机无法为完整的复现包和复编结果预留足够内存。");
        }
        return RecoveryFiles.digest(file);
    }

    static RebuiltZip read(Path file, String expected) throws IOException {
        if (!fileDigest(file).equals(expected)) throw new IOException();
        try {
            var archive = StoredArchive.read(file, PaperPdf.bookByteBudget());
            if (!archive.digest().equals(expected) || archive.materials().size() != 2) throw new IOException();
            var metadata = JSON.readTree(archive.manifest());
            if (metadata == null) throw new IOException();
            byte[] tex = archive.materials().get(Material.SOURCE);
            String source = UTF_8.newDecoder().decode(ByteBuffer.wrap(tex)).toString();
            var draft = ArticleSource.read(source).orElseThrow(IOException::new);
            byte[] pdf = archive.materials().get(Material.PDF);
            var rebuilt = new RebuiltZip(metadata.path("edition").asInt(), metadata.path("rulesSha256").asText(),
                    metadata.path("engine").asText(), draft, pdf, source, archive.readme());
            // Reject alternate local/central names, appended payloads and even harmless-looking extra fields.
            var digest = sha256();
            rebuilt.write(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
            if (!HexFormat.of().formatHex(digest.digest()).equals(expected)) throw new IOException();
            return rebuilt;
        } catch (IllegalArgumentException malformed) {
            throw new IOException();
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new IOException("复现包结构过深或可用内存不足，无法完整核对。");
        }
    }
}
