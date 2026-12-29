package com.xenoamess.cyan_potion.laevateinn.bibliography;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Citation;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CitationEdgeTest {
    @Test void longNumbersAndEscapedFormulaDollarsAgreeInTheDraftAndTheRenderedSource() throws IOException {
        var manuscript = new StringBuilder("Cost $\\text{\\$5}[2]$ and [10000][10001].\n# References\n");
        for (int i = 1; i <= 10_001; i++) manuscript.append('[').append(i).append("] Source\n");
        String body = manuscript.toString();
        for (String text : List.of(body, ArticleSource.write("Sources", body))) {
            var report = BibliographyIndex.scanText(text);
            assertFalse(report.incomplete(), report.issues().toString());
            assertEquals(10_001, report.entries().size());
            assertEquals("10001", report.entries().getLast().key());
            assertEquals(List.of("10000", "10001"), report.citations().stream().map(Citation::key).toList());
            assertTrue(report.unresolved().isEmpty());
        }
    }

    @Test void invalidHugeOrdinalAndAnUnreadableArticleCannotSilentlyDropTheLastClaim() throws IOException {
        String huge = "9".repeat(1000);
        var report = BibliographyIndex.scanText("See [2].\n# References\n[" + huge + "] Broken\n[2] Last");
        assertTrue(report.incomplete());
        assertEquals("2", report.entries().getLast().key());
        assertTrue(report.unresolved().isEmpty());
        String source = ArticleSource.write("Title", "See [1].\n# References\n[1] Source");
        var damaged = BibliographyIndex.scanText(source.substring(0, source.lastIndexOf("%!"))
                .replace("See [1]", "See [1] \\cite{still-visible}"));
        assertTrue(damaged.incomplete());
        assertEquals("still-visible", damaged.citations().getFirst().key());
    }

    @Test void equivalenceIsNotAConditionalAndCitationsInMathTextKeepTheirPositions() throws IOException {
        String line = "  A[7] \\iff B[3] \\quad \\text{see \\cite{proof}}";
        var report = BibliographyIndex.scanText("\ufeff\\begin{equation*}\r\n" + line
                + "\r\n\\end{equation*}\r\n\\bibitem{proof} Example.");
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(List.of(new Citation("proof", "cite",
                new Location("main.tex", 2, line.indexOf("\\cite") + 1),
                new Location("main.tex", 2, line.indexOf("proof") + 1))), report.citations());
        assertTrue(report.unresolved().isEmpty());
        var conditional = BibliographyIndex.scanText("$A \\iff B$\n\\iffalse\\cite{hidden}\\fi");
        assertEquals(new Location("main.tex", 2, 1), conditional.issues().getFirst().location());
    }

    @Test void atSignDelimitersAndLiteralPercentsDoNotHideFollowingCitations() throws IOException {
        String literal = "@example \\cite{sample} % \\bibitem{ghost}@";
        for (String command : List.of("\\verb", "\\lstinline")) {
            String line = command + literal + " \\% \\cite{actual} % \\cite{commented}";
            var report = BibliographyIndex.scanText(line);
            assertFalse(report.incomplete(), report.issues().toString());
            assertTrue(report.entries().isEmpty());
            assertEquals(List.of("actual"), report.citations().stream().map(Citation::key).toList());
            assertEquals(new Location("main.tex", 1, line.indexOf("actual") + 1), report.citations().getFirst().keyAt());
        }
    }

    @Test void singleFileCommandsPreserveCommasAndExplicitExtensionCase(@TempDir Path root) throws IOException {
        Files.createDirectory(root.resolve("章节"));
        String chapter = "章节/Proof, part 1.TeX";
        String database = "章节/Refs.BIB";
        Files.writeString(root.resolve("main.tex"), "\\input{./" + chapter + "}\n\\addbibresource{" + database + "}");
        Files.writeString(root.resolve(chapter), "𝑥 \\cite{sample}");
        Files.writeString(root.resolve(database), "@book{sample,}");
        var report = BibliographyIndex.scan(root, List.of("main.tex", chapter, database));
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(new Location(chapter, 1, 10), report.citations().getFirst().keyAt());
        assertEquals(new Location(database, 1, 7), report.entries().getFirst().location());
        assertTrue(report.unresolved().isEmpty());
        var omitted = BibliographyIndex.scan(root, List.of("main.tex", database));
        assertEquals(1, omitted.issues().size());
        assertTrue(omitted.citations().isEmpty());
    }

    @Test void onlyBibliographyAcceptsAListOfDatabases(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("main.tex"), "\\bibliography{a,b}\n\\addbibresource{a,b.bib}");
        Files.writeString(root.resolve("a.bib"), "@book{first,}");
        Files.writeString(root.resolve("b.bib"), "@book{second,}");
        var report = BibliographyIndex.scan(root, List.of("main.tex", "a.bib", "b.bib"));
        assertEquals(List.of(new Location("main.tex", 2, 1)),
                report.issues().stream().map(BibliographyIndex.Issue::location).toList());
    }
}
