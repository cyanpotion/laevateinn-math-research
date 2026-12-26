package com.xenoamess.cyan_potion.laevateinn.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue.*;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMixedInputTest {
    @TempDir Path home;

    private Path put(String relative, String text) throws IOException {
        Path path = home.resolve(relative);
        Files.createDirectories(path.getParent());
        return Files.writeString(path, text);
    }

    @Test void malformedStateDoesNotMatchAnIndexOrHideTheReadableManuscript() throws IOException {
        put("papers/INDEX.md", "| paper_id | title |\n| --- | --- |\n| true | Listed |");
        put("papers/Example/main.tex", "Synthetic source");
        for (String invalid : new String[]{
                "{\"paper_id\":true,\"title\":[]}", "{\"paper_id\":true}", "{\"paper_id\":2}",
                "{\"paper_id\":\" \"}", "{\"paper_id\":\"true\",\"title\":[]}",
                "{\"title\":null}", "{\"stage\":{}}", "{\"stage\":false}"}) {
            put("papers/Example/research/state.json", invalid);
            var papers = LegacyPreview.scan(home).papers().stream()
                    .collect(Collectors.toMap(LegacyPreview.Candidate::directory, c -> c));
            var paper = papers.get("Example");
            assertTrue(paper.issues().contains(BAD_METADATA), invalid);
            assertFalse(paper.indexed());
            assertTrue(paper.paperId().isEmpty() && paper.title().isEmpty() && paper.stage().isEmpty());
            assertEquals(LegacyPreview.Kind.MAIN, paper.items().getFirst().kind());
            assertTrue(papers.get("true").issues().contains(MISSING));
        }
        put("papers/Example/research/state.json", "{\"paper_id\":\"true\",\"attempts\":1}");
        var valid = LegacyPreview.scan(home).papers();
        assertEquals(1, valid.size());
        assertTrue(valid.getFirst().indexed());
        assertFalse(valid.getFirst().issues().contains(BAD_METADATA));
    }

    @Test void windowsCasingAndBomDoNotHideTheOriginOrAbsoluteTexReferences() throws IOException {
        put(".gitmodules", "\ufeffpath = PAPERS/Example");
        put("papers/INDEX.md", "\ufeff| paper_id | file |\n| --- | --- |\n| demo | [main](Papers/Example/SRC/MAIN.TEX) |");
        put("papers/Example/RESEARCH/STATE.JSON", "\ufeff{\"paper_id\":\"demo\",\"stage\":\"draft\"}");
        put("papers/Example/LEAN/LEAN-TOOLCHAIN", "\ufeffleanprover/lean4:v4.29.0");
        put("papers/Example/LEAN/Sample.LEAN", "import Test");
        var file = put("papers/Example/SRC/MAIN.TEX", "");
        Files.writeString(file, "\\author{Never print me}\n\\input{C:/outside/never-open.tex}", StandardCharsets.UTF_16);
        byte[] before = Files.readAllBytes(file);
        var report = LegacyPreview.scan(home);
        assertEquals(1, report.papers().size());
        var candidate = report.papers().getFirst();
        assertTrue(candidate.indexed() && candidate.registered() && candidate.present());
        assertEquals("demo", candidate.paperId());
        assertEquals("draft", candidate.stage());
        assertEquals("v4.29.0", candidate.leanVersion());
        assertEquals(Set.of(POSSIBLE_IDENTITY, BAD_REFERENCE), candidate.issues());
        assertTrue(candidate.recoveryHints().stream().anyMatch(s -> s.contains("外部依赖")));
        assertFalse(report.toString().contains("outside"));
        assertFalse(report.toString().contains("Never print me"));
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void localBibliographyCountsAsAnAssetWithoutEchoingMetadata() throws IOException {
        put("papers/part/main.tex", "\\bibliography{draft-notes}");
        put("papers/part/draft-notes.bib", "Synthetic reference");
        put("papers/part/research/state.json", "{\"title\":\"Synthetic unpublished title\",\"stage\":\"C:/outside\"}");
        var report = LegacyPreview.scan(home);
        assertFalse(report.papers().getFirst().issues().contains(UNREADABLE));
        assertFalse(report.toString().contains("Synthetic"));
        assertFalse(report.toString().contains("C:/outside"));
        assertFalse(report.papers().getFirst().items().toString().contains("draft-notes"));
    }

    @Test void chapterBibliographiesUseOnlyNonEmptyAssetsBesideTheMainFile() throws IOException {
        put("papers/part/SRC/MAIN.TEX", "\\input{sections/Chapter.TeX}");
        put("papers/part/SRC/sections/Chapter.TeX", "\\bibliography{refs}");
        put("papers/part/SRC/sections/refs.bib", "Wrong directory");
        var missing = LegacyPreview.scan(home).papers().getFirst();
        assertTrue(missing.issues().contains(UNREADABLE));
        assertTrue(missing.recoveryHints().stream().anyMatch(s -> s.contains("书目")));
        var bib = put("papers/part/SRC/refs.bib", "");
        assertTrue(LegacyPreview.scan(home).papers().getFirst().issues().contains(UNREADABLE));

        Files.writeString(bib, "Synthetic reference");
        var complete = LegacyPreview.scan(home).papers().getFirst();
        assertEquals(Set.of(UNREGISTERED), complete.issues());
        assertTrue(complete.recoveryHints().isEmpty());
        Files.delete(bib);
        assertEquals(missing, LegacyPreview.scan(home).papers().getFirst());
    }

    @Test void malformedTextAndInvalidIndexLinksDoNotBlockOrInventOtherPapers() throws IOException {
        put("papers/INDEX.md", """
                | paper_id | file |
                | --- | --- |
                | ghost | [remote](file:///outside/never-open.tex) |
                | [bad](//host/share/main.tex) | unknown |
                | valid | [local](./good/main.tex) |
                """);
        put("papers/broken/RESEARCH/state.JSON", "bad");
        Files.write(put("papers/broken/main.tex", ""), new byte[]{'%', (byte) 0xff, 'a'});
        put("papers/good/main.tex", "A text");
        put("papers/good/AUTHOR_PROFILE.MD", "not for preview");
        var report = LegacyPreview.scan(home);
        assertTrue(report.issues().contains(BAD_REFERENCE));
        var byName = report.papers().stream().collect(Collectors.toMap(LegacyPreview.Candidate::directory, c -> c));
        assertEquals(Set.of("broken", "good"), byName.keySet());
        assertTrue(byName.get("broken").issues().containsAll(Set.of(BAD_METADATA, UNREADABLE)));
        assertEquals(Set.of(PRIVATE_OMITTED), byName.get("good").issues());
        assertEquals(1, byName.get("good").items().size());
    }
}
