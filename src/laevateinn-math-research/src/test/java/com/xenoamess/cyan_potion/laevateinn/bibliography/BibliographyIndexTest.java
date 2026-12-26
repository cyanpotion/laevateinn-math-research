package com.xenoamess.cyan_potion.laevateinn.bibliography;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Citation;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Entry;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Report;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BibliographyIndexTest {
    @TempDir Path root;

    private Report index(String tex, String bib) throws IOException {
        Files.writeString(root.resolve("main.tex"), tex);
        Files.writeString(root.resolve("refs.bib"), bib);
        return BibliographyIndex.scan(root, List.of("main.tex", "refs.bib"));
    }

    @Test void retainsEachKeyAndPhysicalLocationAcrossLinesAndComments() throws IOException {
        String tex = "\ufeff% ignored \\cite{no}\r\n甲 \\citep*[see {a]b}][p.~2]{one,% end\r\n  two, one}\r"
                + "\\Citet*{un% split key\n   known} \\cite{unknown}\n\\bibliography{refs}\n";
        var report = index(tex, "@article{one,year={2001}}\r\n@Book(two, title=\"A\")");
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(List.of("one", "two", "one", "unknown", "unknown"),
                report.citations().stream().map(Citation::key).toList());
        assertEquals(new Location("main.tex", 2, 3), report.citations().getFirst().commandAt());
        assertEquals(new Location("main.tex", 3, 3), report.citations().get(1).keyAt());
        assertEquals(new Location("refs.bib", 2, 7), report.entries().getLast().location());
        assertEquals(report.citations().subList(3, 5), report.unresolved());
        assertEquals(2, report.sha256().size());
        assertEquals(tex, Files.readString(root.resolve("main.tex")));
        assertThrows(UnsupportedOperationException.class, () -> report.entries().clear());
    }

    @Test void distinguishesEscapedCommandsEscapedPercentAndLiteralRegions() throws IOException {
        var report = index("""
                \\\\cite{linebreak} \\\\% \\cite{comment}
                \\verb*|%\\cite{literal}| \\% \\textcite{a}
                \\begin{verbatim}
                 \\cite{internal}
                \\end{verbatim}
                \\begin{comment} \\cite{hidden} \\end{comment}
                \\footnote{\\citeauthor{b}, \\citeyearpar{b}}
                \\end{document}
                \\cite{trailing}
                """, "");
        assertFalse(report.incomplete());
        assertEquals(List.of("a", "b", "b"), report.citations().stream().map(Citation::key).toList());
    }

    @Test void multipleArgumentsAndInlineBibliographyDoNotCollapseDuplicates() throws IOException {
        Report report = index("""
                \\parencites(see)(and)[3]{a}[compare][4]{b,c}
                \\bibitem[Example {1999}]{a} Source.
                \\bibitem{b} More.
                \\nocite{orphan}
                """, "@book{a, year=2000}\n@misc{orphan,}\n@book{stock,}");
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(List.of("a", "b", "c", "orphan"), report.citations().stream().map(Citation::key).toList());
        assertEquals(List.of("bibitem", "book"), report.duplicates().stream().map(Entry::type).toList());
        assertEquals(List.of("stock"), report.unused().stream().map(Entry::key).toList());
        assertEquals(List.of("orphan", "stock"), report.uncited().stream().map(Entry::key).toList());
        assertEquals("c", report.unresolved().getFirst().key());
    }

    @Test void quotedAndNestedBibFieldsCannotFabricateReferences() throws IOException {
        Report report = index("\\nocite{*}", """
                % @article{ghost}
                @Comment{ignore @book{alsoGhost, title="X"}}
                @STRING{ignore="@article{string,}"}
                @preamble{"@type{ignore}"}
                @book(Key_1:2, title="Quoted ) and {\\"o} or @book{fake}", note={100% {test} a@b.xyz})
                @misc{real, title={Book, {A} and @article{other}}, % field comment
                    year=2000}
                """);
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(List.of("Key_1:2", "real"), report.entries().stream().map(Entry::key).toList());
        assertEquals(report.entries(), report.uncited());
        assertTrue(report.unused().isEmpty());
        assertTrue(report.unresolved().isEmpty());
        assertTrue(report.citations().getFirst().bibliographyOnly());
    }

    @Test void inMemoryScanMatchesTheSameBytesAndUsesNoExternalDependencies() throws IOException {
        String manuscript = "\\cite{used}\\input{other}\\bibitem{used} Demo.\r\n";
        Files.writeString(root.resolve("main.tex"), manuscript);
        var report = BibliographyIndex.scanText(manuscript);
        assertEquals(BibliographyIndex.scan(root, List.of("main.tex")), report);
        assertTrue(report.incomplete());
        assertTrue(report.unresolved().isEmpty());
        assertThrows(IOException.class, () -> BibliographyIndex.scanText("\ud800"));
        assertThrows(IOException.class, () -> BibliographyIndex.scanText("a".repeat(8 * 1024 * 1024 + 1)));
    }

    @Test void unresolvedIncludesWrongCaseAndMissingNocite() throws IOException {
        var report = index("\\cite{Abc} \\nocite{notfound}", "@book{abc,}");
        assertEquals(report.citations(), report.unresolved());
        assertEquals(report.entries(), report.unused());
    }

    @Test void dependenciesMustBeExplicitAndNeverReadOnDemand() throws IOException {
        Files.createDirectory(root.resolve("parts"));
        Files.writeString(root.resolve("parts/appendix.tex"), "\\cite{secret}");
        String tex = "\\input{parts/appendix}\\addbibresource[datatype=bibtex]{refs.bib}";
        var omitted = index(tex, "@misc{secret,}");
        assertTrue(omitted.incomplete());
        assertTrue(omitted.citations().isEmpty());
        var selected = BibliographyIndex.scan(root, List.of("main.tex", "parts/appendix.tex", "refs.bib"));
        assertFalse(selected.incomplete());
        assertEquals("parts/appendix.tex", selected.citations().getFirst().keyAt().file());
        assertEquals(omitted.sha256().get("main.tex"), selected.sha256().get("main.tex"));
    }

    @Test void unknownDynamicKeysDoNotHideOtherKeysOrBecomePhantomCitations() throws IOException {
        var report = index("\\cite{before,\\macro{a,b},after,\\escaped\\,key,final}", "");
        assertTrue(report.incomplete());
        assertEquals(2, report.issues().size());
        assertEquals(List.of("before", "after", "final"),
                report.citations().stream().map(Citation::key).toList());
    }

    @Test void unsupportedAndMalformedConstructsStayVisible() throws IOException {
        for (var source : List.of("\\specialcite{x}", "\\cite{\\computed}", "\\cite{x,,y}", "\\cite[without",
                "\\parencites[123]", "\\cite{lost", "\\verb|", "\\begin{lstlisting}", "\\def\\x{a}",
                "\\input{../../outside}", "\\iftrue\\cite{x}\\fi")) {
            assertTrue(index(source, "").incomplete(), source);
        }
        for (var source : List.of("@article{,}", "@book{a, title={unclosed}", "@misc{a, crossref={parent}}")) {
            assertTrue(index("", source).incomplete(), source);
        }
    }

    @Test void rejectsUnlistedTypesTraversalDuplicateInputsAndInvalidUtf8() throws IOException {
        index("", "");
        for (var file : List.of("..\\refs.bib", "/main.tex", "main.tex:stream.tex",
                root.resolve("main.tex").toString(), "paper.json")) {
            assertThrows(IOException.class, () -> BibliographyIndex.scan(root, List.of(file)));
        }
        assertThrows(IOException.class, () -> BibliographyIndex.scan(root, List.of("main.tex", "main.tex")));
        Files.write(root.resolve("main.tex"), new byte[] {(byte) 0xc3, (byte) 0xff});
        assertThrows(IOException.class, () -> BibliographyIndex.scan(root, List.of("main.tex")));
    }
}
