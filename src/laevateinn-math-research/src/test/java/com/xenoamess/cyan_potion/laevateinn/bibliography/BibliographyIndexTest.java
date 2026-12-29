package com.xenoamess.cyan_potion.laevateinn.bibliography;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Citation;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Entry;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Report;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

import static org.junit.jupiter.api.Assertions.*;

class BibliographyIndexTest {
    @TempDir Path root;

    private Report index(String tex, String bib) throws IOException {
        Files.writeString(root.resolve("main.tex"), tex);
        Files.writeString(root.resolve("refs.bib"), bib);
        return BibliographyIndex.scan(root, List.of("main.tex", "refs.bib"));
    }

    @Test void numberedDraftAndCompiledSourceRetainEveryProseMarkerAtTheirOwnCoordinates() throws IOException {
        String body = """
                # Bounds
                At 50% we use [1][2]. The price is \\$7 and $a[2]$ is an index.
                $$[1] = [2]$$
                \\(v[1]\\) by [1]. See also \\[ [2] \\] and [2].
                # References
                [1] Author. Book. 2024. https://example.invalid/a
                [2] Author. Notes [1]. 2025. https://example.invalid/b
                """;
        String archive = ArticleSource.write("An example [9]", body);
        for (String source : List.of(body, archive)) {
            var index = BibliographyIndex.scanText(source.replace("\n", "\r\n"));
            assertFalse(index.incomplete(), index.issues().toString());
            assertEquals(List.of("1", "2", "1", "2"), index.citations().stream().map(Citation::key).toList());
            assertEquals(List.of("1", "2"), index.entries().stream().map(Entry::key).toList());
            assertTrue(index.unresolved().isEmpty());
            assertTrue(index.unused().isEmpty());
            List<String> lines = source.lines().toList();
            int start = lines.indexOf(source.equals(body) ? "# Bounds" : "\\section*{Bounds}");
            assertEquals(new Location("main.tex", start + 2, lines.get(start + 1).indexOf("[1]") + 1),
                    index.citations().getFirst().keyAt());
            assertEquals(new Location("main.tex", start + 4, lines.get(start + 3).lastIndexOf("[2]") + 1),
                    index.citations().getLast().keyAt());
            assertEquals(new Location("main.tex", start + 6, 1), index.entries().getFirst().location());
        }
    }

    @Test void numberedManuscriptWarnsOfUnparsedRowsAndKeepsMissingAndDuplicateKeys() throws IOException {
        var index = BibliographyIndex.scanText("""
                See [1, 2], [4], [1] and [?].
                # REFERENCES
                [1] First. 2023. https://example.invalid/a
                A broken row
                [1] Repeated. 2024. https://example.invalid/b
                [3] Unused. 2025. https://example.invalid/c
                """);
        assertTrue(index.incomplete());
        assertEquals(List.of("4"), index.unresolved().stream().map(Citation::key).toList());
        assertEquals(List.of("1", "1"), index.duplicates().stream().map(Entry::key).toList());
        assertEquals(List.of("3"), index.uncited().stream().map(Entry::key).toList());
        assertTrue(index.issues().stream().anyMatch(issue -> issue.location().line() == 1));
        assertTrue(index.issues().stream().anyMatch(issue -> issue.location().line() == 4));
        assertTrue(index.issues().stream().anyMatch(issue -> issue.location().line() == 5));
    }

    @Test void plainBracketsAndVerbatimExamplesDoNotSwitchOffRegularTexScanning() throws IOException {
        assertTrue(BibliographyIndex.scanText("For example [3].").citations().isEmpty());
        assertTrue(BibliographyIndex.scanText("See [1].\n# References\n[1]  \n").incomplete());
        var index = BibliographyIndex.scanText("""
                \\begin{verbatim}
                Example [1].
                # References
                [1] Example. 2025. https://example.invalid
                \\end{verbatim}
                \\cite{active}
                \\bibitem{active} Genuine item.
                """);
        assertFalse(index.incomplete());
        assertEquals(List.of("active"), index.citations().stream().map(Citation::key).toList());
        assertEquals(List.of("active"), index.entries().stream().map(Entry::key).toList());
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

    @Test void inlineCodeIsNotAnOccurrenceEvenWhenItContainsCommentsOrNestedKeys() throws IOException {
        var report = index("""
                \\lstinline[language=TeX]|% \\cite{sample}| \\cite{real}
                \\mintinline[fontsize=\\small]{tex}{\\cite{{x}}% \\bibitem{ghost}} \\cite{other}
                \\mintinline{tex}|\\cite{example}| \\lstinline%\\cite{fake}%
                \\lstinline{\\nocite{*}} \\verb{\\cite{ \\cite{last}
                """, "@book{real,}@misc{unused,}");
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(List.of("real", "other", "last"), report.citations().stream().map(Citation::key).toList());
        assertEquals(List.of("unused"), report.unused().stream().map(Entry::key).toList());
        assertEquals(new Location("main.tex", 4, 43), report.citations().getLast().keyAt());
    }

    @Test void ambiguousInlineCodeRequestsReviewAndDoesNotHideTheNextLine() throws IOException {
        for (String code : List.of("\\lstinline|\\cite{sample}", "\\mintinline{tex}{\\cite{fake}",
                "\\mintinline[escapeinside=||]{tex}{|\\cite{inner}|}", "\\lstinline[texcl]|% \\cite{maybe}|")) {
            var report = BibliographyIndex.scanText(code + "\n\\cite{next}");
            assertTrue(report.incomplete(), code);
            assertEquals(List.of("next"), report.citations().stream().map(Citation::key).toList());
            assertEquals(new Location("main.tex", 2, 7), report.citations().getFirst().keyAt());
        }
    }

    @Test void volumeCitationsBindToKeysRatherThanVolumesOrPagesInMathAndFootnotes() throws IOException {
        var report = index("""
                \\(x_n\\to 0\\) follows from \\Tvolcite[see]{II}[{Thm.~$[1,2]$}]{limit}.
                \\footnote{Cf. \\fvolcites(also)(below)[see]{3}[20]{bound}%
                   {IV}[9]{limit} and \\volcite{4}{missing}.}
                """, "@book{limit,}@book{bound,}@book{IV,}");
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(List.of("limit", "bound", "limit", "missing"),
                report.citations().stream().map(Citation::key).toList());
        assertEquals(List.of("Tvolcite", "fvolcites", "fvolcites", "volcite"),
                report.citations().stream().map(Citation::command).toList());
        assertEquals(report.citations().get(1).commandAt(), report.citations().get(2).commandAt());
        assertEquals(new Location("main.tex", 3, 12), report.citations().get(2).keyAt());
        assertEquals(List.of("IV"), report.unused().stream().map(Entry::key).toList());
        assertEquals(List.of(report.citations().getLast()), report.unresolved());
        var malformed = BibliographyIndex.scanText("\\volcite{2}[4] \\cite{later}");
        assertTrue(malformed.incomplete());
        assertEquals(List.of("later"), malformed.citations().stream().map(Citation::key).toList());
    }

    @Test void literalFilesAndPercentEncodedUrlsDoNotFabricateOrSwallowManuscriptCitations() throws IOException {
        var report = BibliographyIndex.scanText("""
                \\begin{filecontents*}{example.tex}
                \\cite{sample}\\end{document}
                \\end{filecontents*}
                \\begin{VerbatimOut}{notes.tex}
                \\nocite{*}\\bibitem{example}
                \\end{VerbatimOut}
                \\url{https://example.org/a%20b} \\footnote{\\cite{real}}
                \\nolinkurl|a%20b| $a_n$ \\parencite{second}
                \\href{https://example.org/b%20a}{cf. \\cite{third}}
                """);
        assertFalse(report.incomplete(), report.issues().toString());
        assertTrue(report.entries().isEmpty());
        assertEquals(List.of("real", "second", "third"), report.citations().stream().map(Citation::key).toList());
        assertEquals(new Location("main.tex", 7, 49), report.citations().getFirst().keyAt());
    }

    @Test void escapedListingRequestsManualReviewWithoutTreatingCodeAsEvidence() throws IOException {
        var report = BibliographyIndex.scanText("""
                \\begin{lstlisting}[escapeinside={(*@}{@*)}]
                \\cite{code} (*@ \\cite{maybe} @*)
                \\end{lstlisting}
                \\cite{after}
                """);
        assertTrue(report.incomplete());
        assertEquals(List.of("after"), report.citations().stream().map(Citation::key).toList());
    }

    @Test void aliasDefinitionsDoNotCountAsUsesAndRepeatedUsesKeepTheirLocations() throws IOException {
        var report = index("""
                \\defcitealias{a}{Paper~I} \\defcitealias{b}{Paper~II}
                \\citetalias{a}
                \\citepalias[see][p.~2]{a}
                """, "@misc{a,}@misc{b,}");
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(List.of("citetalias", "citepalias"), report.citations().stream().map(Citation::command).toList());
        assertEquals(List.of("b"), report.uncited().stream().map(Entry::key).toList());
        assertEquals(new Location("main.tex", 2, 13), report.citations().getFirst().keyAt());
        assertEquals(new Location("main.tex", 3, 24), report.citations().getLast().keyAt());
        assertTrue(BibliographyIndex.scanText("\\defcitealias{\\mykey}{Paper~I}").incomplete());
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
        assertThrows(IOException.class, () -> BibliographyIndex.scanText("a\u0000b"));
    }

    @Test void aCitationBeyondEightMiBIsIncludedInBothInventoriesAndBadTrailingBytesAreRejected() throws IOException {
        String manuscript = "a".repeat(8 * 1024 * 1024 + 1) + "\r\n\\cite{tail}";
        var file = Files.writeString(root.resolve("main.tex"), manuscript);
        var selected = List.of("main.tex");
        var index = BibliographyIndex.scanText(manuscript);
        assertEquals(List.of(new Citation("tail", "cite", new Location("main.tex", 2, 1),
                new Location("main.tex", 2, 7))), index.unresolved());
        assertEquals(index, BibliographyIndex.scan(root, selected));
        Files.write(file, new byte[]{(byte) 0xc3}, StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> BibliographyIndex.scan(root, selected));
    }

    @Test void everyRepeatedCitationAndTheFinalMissingKeyRemainVisibleAcrossLargeInventories() throws IOException {
        Files.writeString(root.resolve("main.tex"), "\\cite{seen}\n".repeat(100_000)
                + "\\cite{also-seen,missing}\n\\bibliography{first,last}");
        Files.writeString(root.resolve("first.bib"), "@book{seen,}@article{also-seen,}");
        Files.writeString(root.resolve("last.bib"), "@misc{seen,}");
        var report = BibliographyIndex.scan(root, List.of("main.tex", "first.bib", "last.bib"));
        assertFalse(report.incomplete());
        assertEquals(100_002, report.citations().size());
        assertEquals(List.of(new Citation("missing", "cite", new Location("main.tex", 100_001, 1),
                new Location("main.tex", 100_001, 17))), report.unresolved());
        assertEquals(List.of("first.bib", "last.bib"),
                report.duplicates().stream().map(item -> item.location().file()).toList());
    }

    @Test void databaseListKeepsTheLastSelectedFileWithoutOpeningUnselectedNeighbors() throws IOException {
        var files = new ArrayList<>(List.of("main.tex"));
        var command = new StringJoiner(",", "\\bibliography{", "}");
        for (int i = 1; i <= 258; i++) {
            String name = "part" + i;
            command.add(name);
            files.add(name + ".bib");
            Files.writeString(root.resolve(name + ".bib"), "@book{key" + i + ",}");
        }
        Files.writeString(root.resolve("main.tex"), command + "\n\\cite{key258}");
        var all = BibliographyIndex.scan(root, files);
        assertFalse(all.incomplete());
        assertEquals(258, all.entries().size());
        assertTrue(all.unresolved().isEmpty());
        files.removeLast();
        var subset = BibliographyIndex.scan(root, files);
        assertEquals(1, subset.issues().size());
        assertEquals("key258", subset.unresolved().getFirst().key());
        assertFalse(subset.sha256().containsKey("part258.bib"));
    }

    @Test void longXdataListStillReportsItsMissingLastParent() throws IOException {
        var report = index("\\cite{child}", "@book{child,xdata={" + "known,".repeat(100_001)
                + "unknown}}@xdata{known,}");
        assertEquals(100_002, report.links().size());
        assertEquals("unknown", report.links().getLast().parent());
        assertEquals(1, report.issues().size());
        assertEquals(report.links().getLast().location(), report.issues().getFirst().location());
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

    @Test void groupedCitationsAndChapterIncludesSkipPhysicalCommentsWithoutInventingKeys() throws IOException {
        Files.createDirectory(root.resolve("parts"));
        Files.writeString(root.resolve("main.tex"), """
                \\input parts/% chapter name
                 intro.tex
                \\bibliography{refs}
                """);
        Files.writeString(root.resolve("parts/intro.tex"), """
                \\section{On % \\cite{ignored}
                     bounds}
                \\begin{comment}
                % \\end{comment}
                \\cite{commented}
                \\end{comment}
                \\citetext{\\citealp{one,two}; \\citealt{one}}
                \\parencites(see) % \\cite{ignored}
                  [3]{two}% first
                  [4]{thr% join
                  ee}
                """);
        Files.writeString(root.resolve("refs.bib"), "@misc{one,}@misc{two,}@misc{three,}");
        var report = BibliographyIndex.scan(root, List.of("main.tex", "parts/intro.tex", "refs.bib"));
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(List.of("one", "two", "one", "two", "three"),
                report.citations().stream().map(Citation::key).toList());
        assertEquals(new Location("parts/intro.tex", 10, 7), report.citations().getLast().keyAt());
    }

    @Test void resolvesParentDataAcrossDatabasesWithoutCountingItAsManuscriptCitations() throws IOException {
        index("\\cite{child}\\bibliography{refs,other}", """
                @inproceedings{child,
                  CROSSREF = % field
                  {proc}, title={Crossref, xref = {bogus}}}
                @article{unread, crossref="unreadParent"}
                """);
        Files.writeString(root.resolve("other.bib"), """
                @proceedings{proc, xdata={dates, publisher}}
                @xdata{dates, year=2020}
                @xdata{publisher, publisher="Test, xref=bogus"}
                @book{unreadParent,}
                """);
        Report report = BibliographyIndex.scan(root, List.of("main.tex", "refs.bib", "other.bib"));
        assertFalse(report.incomplete(), report.issues().toString());
        assertEquals(1, report.citations().size());
        assertEquals(4, report.links().size());
        assertEquals(5, report.uncited().size());
        assertEquals(new Location("refs.bib", 2, 3), report.links().getFirst().location());
        assertEquals(List.of("unread", "unreadParent"), report.unused().stream().map(Entry::key).toList());
        assertThrows(UnsupportedOperationException.class, () -> report.links().clear());
    }

    @Test void invalidReferencesAndCyclesRequireReviewWithoutHidingFollowingEntries() throws IOException {
        for (String input : List.of("@misc{a, crossref={missing}}", "@misc{a, crossref={b} # suffix}",
                "@misc{a, xref={a}}", "@misc{a, xref={b}}@misc{b, xdata={a}}",
                "@misc{a, xref={b}}@misc{b,}@misc{b,}")) {
            var report = index("\\cite{a}", input + "@misc{later,}");
            assertTrue(report.incomplete(), input);
            assertEquals("later", report.entries().getLast().key());
            assertTrue(report.unused().stream().anyMatch(e -> e.key().equals("later")));
        }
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

    @Test void importingLinkedCopiesCannotExposeAnUnselectedBibliography() throws IOException {
        Path approved = Files.createDirectory(root.resolve("selected"));
        Files.writeString(approved.resolve("main.tex"), "\\bibliography{refs}");
        Path privateFile = Files.writeString(root.resolve("other.bib"), "@book{PrivateReference,}");
        Path alias = Files.createLink(approved.resolve("refs.bib"), privateFile);
        var names = List.of("main.tex", "refs.bib");
        assertThrows(IOException.class, () -> BibliographyIndex.scan(approved, names));
        Files.delete(alias);
        Files.writeString(alias, "@book{selected,}");
        var report = BibliographyIndex.scan(approved, names);
        assertEquals(List.of("selected"), report.entries().stream().map(Entry::key).toList());
        assertEquals("@book{PrivateReference,}", Files.readString(privateFile));
    }

    @Test void selectedRootMayNotBeAnAliasToAnotherPapersDirectory() throws Exception {
        Path other = Files.createDirectory(root.resolve("other"));
        Files.writeString(other.resolve("refs.bib"), "@book{PrivateReference,}");
        Path alias = root.resolve("selected");
        if (java.io.File.separatorChar == '\\') {
            var link = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), other.toString()).start();
            assertEquals(0, link.waitFor());
        } else Files.createSymbolicLink(alias, other);
        try {
            assertThrows(IOException.class, () -> BibliographyIndex.scan(alias, List.of("refs.bib")));
        } finally {
            Files.delete(alias);
        }
        assertEquals(1, BibliographyIndex.scan(other, List.of("refs.bib")).entries().size());
    }
}
