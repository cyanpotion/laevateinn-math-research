package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Entry;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static com.xenoamess.cyan_potion.laevateinn.reproduce.SnapshotZip.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Schema 2 accepts four exact, stored entries. No path from a ZIP ever reaches the file system. */
final class RebuiltZip {
    private static final JsonMapper JSON = new JsonMapper();
    private static final int DOC_LIMIT = 16 * 1024;
    private static final int LIMIT = Material.SOURCE.limit + Material.PDF.limit + 3 * DOC_LIMIT;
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
               pdflatex --disable-installer --disable-write18 --dont-parse-first-line -halt-on-error -interaction=nonstopmode %2$s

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
    private static final byte[] README = INSTRUCTIONS.formatted("", "main.tex").getBytes(UTF_8);
    // Match TexCompiler's OT1 startup for literal dollar signs while preserving the archived v1 source.
    private static final byte[] DOLLAR_README = INSTRUCTIONS.formatted(
            "\n   Keep the quoted argument intact. It selects the same font as the packaged PDF\n"
                    + "   for literal dollar signs before reading main.tex.",
            "\"\\DeclareTextSymbol{\\textdollar}{OT1}{36}\\input{main.tex}\"")
            .getBytes(UTF_8);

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
        this(edition, rules, engine, draft, pdf, archived, false);
    }

    private RebuiltZip(int edition, String rules, String engine, Notebook.Draft draft, byte[] pdf,
                       String archived, boolean legacyInstructions) throws IOException {
        if (edition < 1 || !rules.matches("[a-f0-9]{64}") || !Set.of("MiKTeX-pdflatex", "TeX-Live-pdflatex").contains(engine)
                || pdf.length < 8 || pdf.length > Material.PDF.limit) throw new IOException();
        this.edition = edition;
        this.rules = rules;
        this.engine = engine;
        this.draft = draft;
        this.pdf = pdf;
        String tex = ArticleSource.regenerate(draft.title(), draft.body(), archived);
        source = tex.getBytes(UTF_8);
        readme = !legacyInstructions && tex.contains("\\$") ? DOLLAR_README : README;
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
        return digest(RecoveryFiles.read(file, LIMIT));
    }

    static RebuiltZip read(Path file, String expected) throws IOException {
        byte[] archive = RecoveryFiles.read(file, LIMIT);
        if (!digest(archive).equals(expected)) throw new IOException();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive), UTF_8)) {
            var metadata = JSON.readTree(entry(zip, "manifest.json", DOC_LIMIT));
            // Earlier schema 2 packages always included the plain command, even for currency.
            boolean legacy = Arrays.equals(entry(zip, "README.md", DOC_LIMIT), README);
            byte[] tex = entry(zip, Material.SOURCE.path, Material.SOURCE.limit);
            String source = UTF_8.newDecoder().decode(ByteBuffer.wrap(tex)).toString();
            var draft = ArticleSource.read(source).orElseThrow(IOException::new);
            byte[] pdf = entry(zip, Material.PDF.path, Material.PDF.limit);
            if (zip.getNextEntry() != null || metadata == null) throw new IOException();
            var rebuilt = new RebuiltZip(metadata.path("edition").asInt(), metadata.path("rulesSha256").asText(),
                    metadata.path("engine").asText(), draft, pdf, source, legacy);
            // Reject alternate local/central names, appended payloads and even harmless-looking extra fields.
            var digest = sha256();
            rebuilt.write(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
            if (!HexFormat.of().formatHex(digest.digest()).equals(expected)) throw new IOException();
            return rebuilt;
        } catch (IllegalArgumentException malformed) {
            throw new IOException();
        }
    }

    private static byte[] entry(ZipInputStream zip, String name, int limit) throws IOException {
        var entry = zip.getNextEntry();
        if (entry == null || !name.equals(entry.getName()) || entry.getMethod() != ZipEntry.STORED
                || entry.getSize() != entry.getCompressedSize() || entry.getSize() < 1 || entry.getSize() > limit) {
            throw new IOException();
        }
        byte[] data = zip.readNBytes((int) entry.getSize());
        if (data.length != entry.getSize() || zip.read() != -1) throw new IOException();
        return data;
    }
}
