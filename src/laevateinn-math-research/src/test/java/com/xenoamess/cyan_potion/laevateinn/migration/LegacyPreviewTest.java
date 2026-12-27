package com.xenoamess.cyan_potion.laevateinn.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.*;
import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue.*;
import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class LegacyPreviewTest {
    @TempDir Path root;

    private Path source() {
        return root.resolve("旧稿 Lævateinn");
    }

    private Path put(String relative, String body) throws IOException {
        Path file = source().resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, body);
    }

    private static Map<String, Candidate> byName(Report report) {
        return report.papers().stream().collect(Collectors.toMap(Candidate::directory, c -> c));
    }

    @Test void reconcilesRegistrationWithDiskWithoutCreatingAnything() throws Exception {
        put(".gitmodules", """
                [submodule "test"]
                    path = "papers/旧 题"
                    url = https://private.example.invalid
                [submodule "empty"]
                    path = papers/empty
                """);
        put("papers/INDEX.md", """
                # Catalog
                | 论文 ID | 标题 |
                | --- | --- |
                | `test_001` | Previous draft |
                | missing | Unchecked |
                [empty](./empty/)
                """);
        var main = put("papers/旧 题/src/main.tex", "abc");
        var timestamp = Files.getLastModifiedTime(main);
        put("papers/旧 题/research/state.json", """
                {"paper_id":"test_001","title":"Two paths","stage":"draft","attempts":100,"email":"not-for-output"}
                """);
        Files.createDirectories(source().resolve("papers/empty"));
        put("papers/unknown/main.pdf", "%PDF-1.4\n%%EOF");
        Path target = root.resolve("shelf");
        Report report = LegacyPreview.scan(source(), target, DEFAULT);
        var papers = byName(report);
        assertEquals(Set.of("旧 题", "unknown", "missing", "empty"), papers.keySet());
        var source = papers.get("旧 题");
        assertTrue(source.present() && source.indexed() && source.registered());
        assertEquals("Two paths", source.title());
        assertEquals("draft", source.stage());
        assertEquals("test_001", source.paperId());
        assertTrue(source.issues().contains(POSSIBLE_IDENTITY));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                source.items().stream().filter(i -> i.kind() == MAIN).findFirst().orElseThrow().sha256());
        assertTrue(papers.get("missing").issues().contains(MISSING));
        assertTrue(papers.get("missing").recoveryHints().getFirst().contains("仅有索引"));
        var empty = papers.get("empty");
        assertTrue(empty.recoveryHints().getFirst().contains("未检出"));
        assertTrue(report.recoveryHints().isEmpty());
        assertTrue(empty.present() && empty.registered() && empty.indexed() && empty.issues().contains(EMPTY));
        assertTrue(papers.get("unknown").issues().containsAll(Set.of(PDF_ONLY, UNREGISTERED)));
        assertFalse(report.toString().contains("private.example.invalid"));
        assertFalse(report.toString().contains("not-for-output"));
        assertFalse(Files.exists(target));
        assertEquals(timestamp, Files.getLastModifiedTime(main));
        assertEquals("abc", Files.readString(main));
        assertEquals(report, LegacyPreview.scan(source()));
    }

    @Test void separatesPrivateAndUnverifiedFilesWithoutExecutingThem() throws IOException {
        put("papers/test/main.tex", "\\author{Private Person}");
        put("papers/test/src/section.tex", "Section");
        put("papers/test/figures/figure.pdf", "%PDF-1.5\n%%EOF");
        put("papers/test/main.pdf", "%PDF-1.5\n%%EOF");
        put("papers/test/references/paper.bib", "bibliography");
        put("papers/test/experiments/check.py", "raise RuntimeError()");
        put("papers/test/lean/lakefile.lean", "import Lake");
        put("papers/test/lean/lean-toolchain", "stable");
        put("papers/test/lean/.lake/packages/t/Test.lean", "ignore");
        put("papers/test/research/claims.json", "{}");
        for (String name : List.of("private/scan.pdf", ".env", "journal/decisions.pdf", "auth.json",
                "authors.md", ".git/config", ".git/hooks/post-checkout", "run.exe", "credentials.csv")) {
            put("papers/test/" + name, "NOT IN REPORT");
        }
        var paper = LegacyPreview.scan(source()).papers().getFirst();
        assertEquals(Set.of(MAIN, SOURCE, PDF, ATTACHMENT, BIBLIOGRAPHY, EXPERIMENT, LEAN, LEAN_LOCK, EVIDENCE),
                paper.items().stream().map(Item::kind).collect(Collectors.toSet()));
        assertEquals(9, paper.items().size());
        assertTrue(paper.issues().containsAll(Set.of(PRIVATE_OMITTED, UNRECOGNIZED_OMITTED, POSSIBLE_IDENTITY)));
        assertFalse(paper.issues().contains(MISSING_LEAN_LOCK));
        assertTrue(paper.issues().contains(UNPINNED_LEAN));
        assertFalse(paper.toString().contains("Private Person"));
        assertFalse(paper.toString().contains("NOT IN REPORT"));
    }

    @Test void retainsBothCopiesAndFlagsConflictingClaims() throws IOException {
        for (String name : List.of("a", "b")) {
            put("papers/" + name + "/research/state.json", """
                    {"paper_id":"same","title":"Same title"}
                    """);
            put("papers/" + name + "/main.tex", "First");
        }
        put("papers/a/src/main.tex", "Additional source");
        put("papers/a/lean/Proof.lean", "theorem Example : True := trivial");
        put("papers/b/unused.pdf", "bad header");
        put("papers/c/research/state.json", "{\"paper_id\":\"one\",\"paper_id\":\"two\"}");
        var papers = byName(LegacyPreview.scan(source()));
        for (String name : List.of("a", "b")) {
            assertTrue(papers.get(name).issues().containsAll(Set.of(DUPLICATE_CONTENT, DUPLICATE_ID, DUPLICATE_TITLE)));
        }
        assertTrue(papers.get("a").issues().containsAll(Set.of(AMBIGUOUS_MAIN, MISSING_LEAN_LOCK)));
        assertTrue(papers.get("b").issues().contains(BAD_PDF_HEADER));
        assertTrue(papers.get("c").issues().contains(BAD_METADATA));
        assertTrue(papers.get("c").paperId().isEmpty());
    }

    @Test void limitsByteCountAndDepthBeforeReadingAndIncludesOtherPapers() throws IOException {
        put("papers/a/big.pdf", "X".repeat(4096));
        put("papers/a/nested/section.tex", "omit");
        put("papers/a/main.tex", "abc");
        put("papers/b/main.tex", "xyz");
        var report = LegacyPreview.scan(source(), null, new Limits(30, 1, 100, 4));
        var papers = byName(report);
        assertEquals(3, report.bytes());
        assertTrue(papers.get("a").issues().containsAll(Set.of(TOO_LARGE, DEPTH_LIMIT)));
        assertTrue(papers.get("b").issues().contains(TOTAL_LIMIT));
        assertTrue(report.issues().contains(TOTAL_LIMIT));
        assertTrue(LegacyPreview.scan(source(), null, new Limits(1, 1, 1, 1)).issues().contains(ENTRY_LIMIT));
    }

    @Test void ignoresLegacyIndexLinksContainingReservedDeviceNames() throws IOException {
        put("papers/INDEX.md", """
                [first](./one/CoM¹.tex)
                [second](./two/nul%20.proof.tex)
                [third](./LPT³/main.tex)
                [fourth](./four/conout$.pdf)
                [valid](./normal/COM10.tex)
                """);
        var report = LegacyPreview.scan(source());
        assertTrue(report.issues().contains(BAD_REFERENCE));
        assertEquals(Set.of("normal"), byName(report).keySet());
        assertTrue(report.papers().getFirst().indexed());
    }

    @Test void neverResolvesRemoteOrEscapingRegistryPaths() throws IOException {
        put(".gitmodules", "path = ../papers/leak\npath = C:/tmp\npath = papers/../escape");
        put("papers/INDEX.md", """
                [remote](https://invalid.example)
                [traversal](./a/../../secret.md)
                [local](./new%20copy/src/main.tex)
                """);
        put("papers/new copy/src/main.tex", "document");
        var report = LegacyPreview.scan(source());
        assertTrue(report.issues().contains(BAD_REFERENCE));
        assertEquals(1, report.papers().size());
        assertTrue(report.papers().getFirst().indexed());
        assertFalse(report.papers().getFirst().registered());
        assertThrows(IOException.class, () -> LegacyPreview.scan(source(), root, DEFAULT));
        assertThrows(IOException.class, () -> LegacyPreview.scan(source(), source().resolve("out"), DEFAULT));
    }

    @Test void neitherAssumesLatestNorSilentlyPicksBetweenIncompatibleLocks() throws IOException {
        put("papers/a/lean/lean-toolchain", "leanprover/lean4:v4.23.0\n");
        put("papers/b/lean-toolchain", "4.23.0");
        put("papers/b/lean/lean-toolchain", "v4.32.0");
        var papers = byName(LegacyPreview.scan(source()));
        assertEquals("v4.23.0", papers.get("a").leanVersion());
        assertTrue(papers.get("b").leanVersion().isEmpty());
        assertTrue(papers.get("b").issues().contains(CONFLICTING_LEAN));
    }

    @Test void missingIndexAndSubmoduleHintsNeverRevealPrivateRegistration() throws IOException {
        put(".gitmodules", "path = papers/unavailable\nurl = https://invalid.example/hidden");
        put("papers/local/main.tex", "draft");
        Report report = LegacyPreview.scan(source());
        assertTrue(report.recoveryHints().getFirst().contains("INDEX.md"));
        var papers = byName(report);
        assertTrue(papers.get("local").recoveryHints().isEmpty());
        var missing = papers.get("unavailable");
        assertTrue(missing.registered() && !missing.present() && missing.issues().contains(MISSING));
        String hint = missing.recoveryHints().getFirst();
        assertTrue(hint.contains("本机已检出的副本"));
        assertFalse(hint.contains("unavailable") || hint.contains("invalid.example"));
        assertFalse(Files.exists(source().resolve("papers/unavailable")));

        Report capped = LegacyPreview.scan(source(), null, new Limits(1, 3, 100, 200));
        assertTrue(capped.issues().contains(ENTRY_LIMIT));
        assertTrue(capped.recoveryHints().getFirst().contains("扫描未完成"));
        assertTrue(capped.papers().stream().allMatch(c -> c.recoveryHints().isEmpty()));
    }

    @Test void linkedIdColumnMustAgreeWithTheLocalResearchRecord() throws IOException {
        put("papers/INDEX.md", """
                | paper_id | manuscript |
                | --- | --- |
                | original | [TeX](./first/main.tex) |
                | [matching](./second/) | [TeX](./second/main.tex) |
                | [outside](https://invalid.example) | ignored |
                | mixed | [TeX](./third/main.tex) |
                | different | [TeX](./third/main.tex) |
                """);
        for (String folder : List.of("first", "second", "third")) {
            put("papers/" + folder + "/main.tex", folder);
            put("papers/" + folder + "/research/state.json",
                    "{\"paper_id\":\"" + (folder.equals("second") ? "matching" : folder) + "\"}");
        }
        var papers = byName(LegacyPreview.scan(source()));
        assertEquals(Set.of("first", "second", "third"), papers.keySet());
        assertTrue(papers.values().stream().allMatch(Candidate::indexed));
        assertTrue(papers.get("first").issues().contains(BAD_METADATA));
        assertEquals("first", papers.get("first").paperId());
        assertTrue(papers.get("first").recoveryHints().getFirst().contains("INDEX.md"));
        assertFalse(papers.get("first").recoveryHints().getFirst().contains("original"));
        assertTrue(papers.get("third").issues().contains(BAD_METADATA));
        assertFalse(papers.get("second").issues().contains(BAD_METADATA));
    }

    @Test void preflightUsesOnlyTheScannedTexChaptersAndFigureSnapshots() throws IOException {
        put("papers/demo/src/main.tex", " ".repeat(9000) + """
                \\documentclass{article}
                \\begin{document}
                % \\input{unused}
                \\input{chapter}
                \\end{document}
                """);
        put("papers/demo/src/chapter.tex", "\\includegraphics{figures/plot}");
        var paper = LegacyPreview.scan(source()).papers().getFirst();
        assertTrue(paper.issues().contains(UNREADABLE));
        assertTrue(paper.recoveryHints().getFirst().contains("插图"));
        assertFalse(paper.recoveryHints().getFirst().contains("plot"));
        put("papers/demo/src/figures/plot.png", "synthetic file");
        assertEquals(Set.of(UNREGISTERED), LegacyPreview.scan(source()).papers().getFirst().issues());
        put("papers/demo/src/chapter.tex", "\\input{../unapproved}");
        assertTrue(LegacyPreview.scan(source()).papers().getFirst().issues().contains(BAD_REFERENCE));
        put("papers/demo/src/chapter.tex", "\\input{main}");
        assertTrue(LegacyPreview.scan(source()).papers().getFirst().issues().contains(BAD_REFERENCE));
        put("papers/demo/src/chapter.tex", "a".repeat(4 * 1024 * 1024));
        var capped = LegacyPreview.scan(source()).papers().getFirst();
        assertTrue(capped.issues().contains(TOO_LARGE));
        assertTrue(capped.recoveryHints().stream().anyMatch(hint -> hint.contains("4 MiB")));
    }

    @Test void lateIdentityMarkersSpanningReadBoundariesAreFlaggedWithoutRetainingProse() throws Exception {
        for (int position : List.of(8192, 8192 + 32768)) {
            var path = put("papers/test/main.md", "x".repeat(position - 4) + "\\author{Private Example}");
            var paper = LegacyPreview.scan(source()).papers().getFirst();
            assertTrue(paper.issues().contains(POSSIBLE_IDENTITY));
            assertFalse(paper.toString().contains("Private Example"));
            assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(Files.readAllBytes(path))), paper.items().getFirst().sha256());
        }
    }

    @Test void detectsChangedFileDuringPreview() throws IOException {
        Path path = put("papers/test/main.tex", "Before");
        var prior = PreviewFiles.inspect(path);
        Files.writeString(path, "After");
        var error = assertThrows(IOException.class, () -> PreviewFiles.snapshot(path, prior, 8192));
        assertEquals(FILE_CHANGED, PreviewFiles.reason(error));
    }
}
