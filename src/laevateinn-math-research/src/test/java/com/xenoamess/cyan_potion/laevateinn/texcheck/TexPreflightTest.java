package com.xenoamess.cyan_potion.laevateinn.texcheck;

import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight.Issue;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight.Report;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class TexPreflightTest {
    private static String article(String body) {
        return "\\documentclass[11pt]{article}\r\n\\begin{document}\r\n" + body + "\r\n\\end{document}\r\n";
    }

    @Test
    void readsTheApprovedSnapshotOnlyAndResolvesForwardCrossFileReferences() {
        var files = Map.of(
                "manuscript/main.tex", article("""
                        \\Cref{thm:main, eq:first}, \\eqref{eq:first}, \\ref*{thm:main}
                        \\input{sections/introduction}
                        \\includegraphics[width=0.9\\linewidth]{fig/counts}
                        \\include{appendix}
                        \\cite{separatelyAudited}
                        """),
                "manuscript/sections/introduction.tex", "\\begin{theorem}\\label{thm:main}Claim.\\end{theorem}\\input proof",
                "manuscript/proof.tex", "\\begin{equation}\\label{eq:first}a=b\\end{equation}",
                "manuscript/appendix.tex", "\\Crefrange{thm:main}{eq:first}",
                "private.tex", "\\openout");
        Report report = TexPreflight.inspect("manuscript/main.tex", files, Set.of("manuscript/fig/counts.pdf"));
        assertTrue(report.issues().isEmpty(), report::summary);
        assertEquals(List.of("manuscript/main.tex", "manuscript/sections/introduction.tex",
                "manuscript/proof.tex", "manuscript/appendix.tex"), report.inspected());
        assertTrue(report.summary().contains("不能证明"));
        assertThrows(UnsupportedOperationException.class, () -> report.inspected().clear());
        assertThrows(UnsupportedOperationException.class, () -> report.issues().clear());
    }

    @Test
    void noInspectionOfFilesMissingFromExplicitMap() {
        var report = TexPreflight.inspect(article("\\input{main-missing}\n\\includegraphics{absent.pdf}"));
        assertEquals(List.of(MISSING_FILE, MISSING_FILE), report.issues().stream().map(Issue::kind).toList());
        assertEquals(List.of(3, 4), report.issues().stream().map(Issue::line).toList());
        assertEquals(List.of("main.tex"), report.inspected());
        assertEquals(MISSING_FILE, TexPreflight.inspect("main.tex", Map.of(), Set.of()).issues().getFirst().kind());
    }

    @Test
    void rejectsTraversalAndAbsolutePathsEvenWhenAnEntryIsSupplied() {
        for (String name : List.of("../secret", "/secret", "C:/test", "asset/../test", ".git/secret",
                "tex/.. /test", "tex//test", "~/secret", "paper.tex:other", "//server/secret")) {
            var file = "main.tex";
            var report = TexPreflight.inspect(file, Map.of(file, article("\\input{" + name + "}"),
                    name + ".tex", "\\openout"), Set.of());
            assertEquals(List.of(file), report.inspected());
            assertEquals(INVALID_PATH, report.issues().getFirst().kind(), name);
            assertFalse(report.summary().contains(name));
        }
        assertEquals(INVALID_PATH, TexPreflight.inspect("C:\\test.tex", Map.of(), Set.of()).issues().getFirst().kind());
        assertEquals(UNSUPPORTED, TexPreflight.inspect(article("\\include{\\generated}")).issues().getFirst().kind());
    }

    @Test
    void dependenciesCannotSilentlyPointOutsideThePaperOrExposeNames() {
        var report = TexPreflight.inspect("""
                \\documentclass[11pt]{../private/local}
                \\usepackage{amsmath, ../../private/style}
                \\RequirePackage{private/../../../package}
                \\begin{document}
                \\bibliography{refs, % split list
                 ../private/library}
                \\addbibresource[datatype=bibtex]{C:/private/library.bib}
                \\bibliographystyle{/private/style}
                \\end{document}
                """);
        assertEquals(List.of(1, 2, 3, 5, 7, 8), report.issues().stream().map(Issue::line).toList());
        assertTrue(report.issues().stream().allMatch(i -> i.kind() == INVALID_PATH));
        assertEquals(List.of("main.tex"), report.inspected());
        assertFalse(report.summary().contains("private"));
    }

    @Test
    void checkingDependencyNamesDoesNotReadTheBibliographyOrRequireInstalledStylesInTheSnapshot() {
        var report = TexPreflight.inspect("""
                \\documentclass[11pt]{article}
                \\usepackage[utf8]{inputenc}
                \\usepackage{amsmath,amssymb}
                \\addbibresource[datatype=bibtex]{./refs/articles.bib}
                \\begin{document}
                \\verb|\\addbibresource{../private.bib}|
                \\bibliography{./books, refs/articles}
                \\bibliographystyle{plain}
                \\end{document}
                """);
        assertTrue(report.issues().isEmpty(), report::summary);
        assertEquals(List.of("main.tex"), report.inspected());
    }

    @Test
    void explicitSnapshotsResolveBibliographiesFromTheMainFolderWithoutReadingTheirContents() {
        var sources = Map.of(
                "draft/main.tex", article("\\input{chapters/ch.1}\\include{appendix}"),
                "draft/chapters/ch.1.tex", """
                        \\bibliography{works, % split
                          refs/other.bib}
                        \\nobibliography{internals}
                        \\nobibliography*
                        % \\bibliography{commented}
                        """,
                "draft/appendix.tex", """
                        \\addbibresource[datatype=bibtex]{./latest.bib}
                        \\addglobalbib{shared.bib}
                        \\addsectionbib{supplement.bib}
                        \\verb|\\bibliography{demo}|
                        """,
                "draft/latest.bib", "\\input{not-tex}\\openout");
        var assets = Set.of("draft/works.bib", "draft/refs/other.bib", "draft/internals.bib",
                "draft/latest.bib", "draft/shared.bib", "draft/supplement.bib");
        var complete = TexPreflight.inspect("draft/main.tex", sources, assets);
        assertTrue(complete.issues().isEmpty(), complete::summary);
        assertEquals(List.of("draft/main.tex", "draft/chapters/ch.1.tex", "draft/appendix.tex"), complete.inspected());
        var missing = TexPreflight.inspect("draft/main.tex", sources, Set.of("draft/chapters/works.bib"));
        assertEquals(List.of(1, 1, 3, 1, 2, 3), missing.issues().stream().map(Issue::line).toList());
        assertTrue(missing.issues().stream().allMatch(i -> i.kind() == MISSING_FILE && i.message().contains("书目")));
        assertFalse(missing.summary().contains("internals"));
    }

    @Test
    void explicitTexSuffixCasingKeepsTheRealSourceAndCycleLocation() {
        var files = Map.of("MAIN.TEX", article("\\input{Section.TeX}"),
                "Section.TeX", "\\bibliography{Works.BIB}\n\\input{MAIN.TEX}\n\\input{C:/outside/PRIVATE.tex}",
                "Section.tex", "\\bibliography{unrelated}");
        var check = TexPreflight.inspect("MAIN.TEX", files, Set.of("Works.BIB"));
        assertEquals(List.of("MAIN.TEX", "Section.TeX"), check.inspected());
        assertEquals(List.of(INCLUDE_CYCLE, INVALID_PATH), check.issues().stream().map(Issue::kind).toList());
        assertTrue(check.issues().stream().allMatch(issue -> issue.file().equals("Section.TeX")));
        assertEquals(List.of(2, 3), check.issues().stream().map(Issue::line).toList());
        assertFalse(check.summary().contains("PRIVATE"));
    }

    @Test
    void skippedChaptersCannotSatisfyReferencesOrCreateCyclesButPlainInputStillRuns() {
        var sources = Map.of("main.tex", """
                \\documentclass{article}
                \\includeonly{selected, % continuation
                    ./second}
                \\begin{document}
                \\include{skipped}
                \\include{missing}
                \\include{selected}
                \\include{second}
                \\input{extra}
                \\ref{hidden}\\ref{shown}
                \\end{document}
                """,
                "skipped.tex", "\\label{hidden}\\input{main}\\bibliography{unused}",
                "selected.tex", "\\input{part}",
                "part.tex", "\\include{./selected}",
                "second.tex", "\\label{shown}",
                "extra.tex", "\\bibliography{missing}");
        var check = TexPreflight.inspect("main.tex", sources, Set.of());
        assertEquals(List.of("main.tex", "selected.tex", "part.tex", "second.tex", "extra.tex"), check.inspected());
        assertEquals(List.of(UNSUPPORTED, INCLUDE_CYCLE, MISSING_FILE, UNKNOWN_LABEL),
                check.issues().stream().map(Issue::kind).toList());
        assertEquals(List.of("main.tex", "part.tex", "extra.tex", "main.tex"),
                check.issues().stream().map(Issue::file).toList());
        assertTrue(check.summary().contains("已跳过"));
    }

    @Test
    void emptySelectionAndUnresolvedSelectionAreDifferentAndCannotHideSkippedWork() {
        var root = "\\documentclass{article}\\includeonly{%s}\\begin{document}\\include{x}\\end{document}";
        var empty = TexPreflight.inspect("main.tex", Map.of("main.tex", root.formatted(""),
                "x.tex", "\\input{main}"), Set.of());
        assertEquals(List.of(UNSUPPORTED), empty.issues().stream().map(Issue::kind).toList());
        assertEquals(List.of("main.tex"), empty.inspected());
        var dynamic = TexPreflight.inspect("main.tex", Map.of("main.tex", root.formatted("\\list"),
                "x.tex", "\\input{main}"), Set.of());
        assertEquals(List.of(UNSUPPORTED, INCLUDE_CYCLE), dynamic.issues().stream().map(Issue::kind).toList());
        for (String macro : List.of("subfile", "subfileinclude", "subinputfrom", "includefrom")) {
            var unsupported = TexPreflight.inspect(article("\\" + macro + "{chapter}"));
            assertEquals(List.of(UNSUPPORTED), unsupported.issues().stream().map(Issue::kind).toList());
        }
        var traversal = TexPreflight.inspect(article("\\addglobalbib{../PRIVATE}\\nobibliography{../PRIVATE}"));
        assertEquals(List.of(INVALID_PATH, INVALID_PATH), traversal.issues().stream().map(Issue::kind).toList());
        assertFalse(traversal.summary().contains("PRIVATE"));
    }

    @Test
    void reportsLiteralExternalActionsWithoutExposingArguments() {
        var report = TexPreflight.inspect(article("""
                \\immediate\\write18{PRIVATE-TEXT}
                \\directlua{PRIVATE-TEXT}
                \\input "|PRIVATE-TEXT"
                \\begin{filecontents}{PRIVATE-TEXT}
                \\end{filecontents}
                \\ShellEscape{PRIVATE-TEXT}
                \\openout1=PRIVATE-TEXT
                \\newcommand{\\example}{\\special{PRIVATE-TEXT}}
                """));
        assertEquals(List.of(3, 4, 5, 6, 8, 9, 10), report.issues().stream().map(Issue::line).toList());
        assertTrue(report.issues().stream().allMatch(i -> i.kind() == EXTERNAL_ACTION));
        assertFalse(report.toString().contains("PRIVATE-TEXT"));
        assertFalse(report.summary().contains("PRIVATE-TEXT"));
    }

    @Test
    void reportsFancyvrbFileOutputWithoutInterpretingWrittenExamplesAsPartOfTheManuscript() {
        var report = TexPreflight.inspect("""
                \\documentclass{article}
                \\usepackage{fancyvrb}
                \\begin{document}
                \\begin{VerbatimOut}{PRIVATE-example.tex}
                \\input{PRIVATE-example}\\label{example}
                \\end{VerbatimOut}
                \\ref{example}
                \\end{document}
                """);
        assertEquals(List.of(EXTERNAL_ACTION, UNKNOWN_LABEL), report.issues().stream().map(Issue::kind).toList());
        assertEquals(List.of(4, 7), report.issues().stream().map(Issue::line).toList());
        assertFalse(report.summary().contains("PRIVATE"));
    }

    @Test
    void literalTextCommentsAndEscapesDoNotBecomeCommands() {
        var report = TexPreflight.inspect(article("""
                \\textbackslash{}input\\{missing\\} cost \\$4 and 10\\% \\& \\#
                \\\\% \\ShellEscape{never}
                \\verb+\\write18{never}+ \\verb*|\\label{unused}|
                \\begin{verbatim}
                % Anything here, even unmatched { and \\input{private}.
                \\end{verbatim}
                \\(x \\in \\{0, 1\\}\\) and $x = 1$.
                \\[x^2=1\\]
                """));
        assertTrue(report.issues().isEmpty(), report::summary);
    }

    @Test
    void duplicateAndMissingLabelsReportTheRightFileAndLine() {
        var report = TexPreflight.inspect("main.tex", Map.of(
                "main.tex", article("10\\%\\label{eq:x}\n\\input% read next\n{part}\n\\ref{ok}"),
                "part.tex", "% comment\r\\label{ok}\r\n\\label{eq:x}\n\\Cref{eq:x,eq:no}"), Set.of());
        assertEquals(List.of(DUPLICATE_LABEL, UNKNOWN_LABEL), report.issues().stream().map(Issue::kind).toList());
        assertTrue(report.issues().stream().allMatch(i -> i.file().equals("part.tex")));
        assertEquals(List.of(3, 4), report.issues().stream().map(Issue::line).toList());
        assertTrue(report.summary().contains("main.tex 第 3 行"));
        assertTrue(report.summary().contains("part.tex 第 4 行"));
    }

    @Test
    void referencesCannotBeSatisfiedByAnAppendixAfterTheDocumentEnd() {
        var report = TexPreflight.inspect("main.tex", Map.of(
                "main.tex", article("\\ref{PRIVATE}\n\\input{final}") + "% ignored\n\\label{PRIVATE}\n\\openout0=PRIVATE",
                "final.tex", "\\end{document}"), Set.of());
        assertTrue(report.issues().stream().anyMatch(i -> i.kind() == UNKNOWN_LABEL && i.line() == 3), report::summary);
        assertTrue(report.issues().stream().anyMatch(i -> i.kind() == STRUCTURE && i.line() == 5
                && i.message().contains("final.tex 第 1 行")), report::summary);
        assertTrue(report.issues().stream().anyMatch(i -> i.kind() == EXTERNAL_ACTION && i.line() == 8));
        assertFalse(report.summary().contains("PRIVATE"));
        assertTrue(TexPreflight.inspect(article("Text.") + "\n  % \\label{comment}\n").issues().isEmpty());
    }

    @Test
    void allAffectedLinesAreLocatedForRepeatedAndPageRangeReferences() {
        var report = TexPreflight.inspect("main.tex", Map.of(
                "main.tex", article("\\ref{PRIVATE}\\ref{PRIVATE}\n\\input{part}\n\\label{known}"),
                "part.tex", "\\Cpageref*{known, PRIVATE}\n\\cpagerefrange{known}{PRIVATE}\n\\labelcref{PRIVATE}"),
                Set.of());
        assertEquals(List.of("main.tex", "part.tex", "part.tex", "part.tex"),
                report.issues().stream().map(Issue::file).toList(), report::summary);
        assertEquals(List.of(3, 1, 2, 3), report.issues().stream().map(Issue::line).toList());
        assertTrue(report.issues().stream().allMatch(i -> i.kind() == UNKNOWN_LABEL));
        assertFalse(report.summary().contains("PRIVATE"));
    }

    @Test
    void nestedIncludeCyclesDoNotHideTheNextProblem() {
        var report = TexPreflight.inspect("main.tex", Map.of(
                "main.tex", article("\\input{x}\n\\ref{missing}"),
                "x.tex", "\\input{./main.tex}"), Set.of());
        assertEquals(List.of(INCLUDE_CYCLE, UNKNOWN_LABEL), report.issues().stream().map(Issue::kind).toList());
        assertEquals("x.tex", report.issues().getFirst().file());
        assertEquals(4, report.issues().getLast().line());
    }

    @Test
    void multipleInclusionsReallyRepeatTheSameLabel() {
        var report = TexPreflight.inspect("main.tex", Map.of(
                "main.tex", article("\\input{x}\\input{x}"),
                "x.tex", "\\label{repeated}"), Set.of());
        assertEquals(List.of(DUPLICATE_LABEL), report.issues().stream().map(Issue::kind).toList());
    }

    @Test
    void unsupportedOrMalformedArgumentsCannotHideNestedCommands() {
        var report = TexPreflight.inspect(article("\\label{\\write18{hidden}}\\includegraphics[\\directlua{}]{test}"));
        assertEquals(List.of(UNSUPPORTED, EXTERNAL_ACTION, UNSUPPORTED, EXTERNAL_ACTION),
                report.issues().stream().map(Issue::kind).toList());
    }

    @Test
    void removesIndentationAfterCommentsButRetainsOriginalPositions() {
        var source = article("""
                \\input% main
                  {sect% continuation
                    ions}
                \\ref{thm:% same identifier
                     one}
                \\ref{missing}
                """);
        Report report = TexPreflight.inspect("main.tex", Map.of("main.tex", source,
                "sections.tex", "\\label{thm:one}"), Set.of());
        assertEquals(List.of("main.tex", "sections.tex"), report.inspected());
        assertEquals(List.of(UNKNOWN_LABEL), report.issues().stream().map(Issue::kind).toList());
        assertEquals(8, report.issues().getFirst().line());
    }

    @Test
    void computedNamesAreNotTreatedAsLiteralKeysOrApprovedFiles() {
        for (String body : List.of(
                "\\newcommand{\\link}[1]{\\label{#1}\\ref{#1}}",
                "\\newcommand{\\fig}[1]{\\includegraphics{fig/#1}}",
                "\\input part\\suffix",
                "\\input{part^^61}",
                "\\documentclass[foo=^^61]{article}",
                "\\input part% unknown suffix\n  \\suffix")) {
            String source = body.startsWith("\\documentclass") ? body + "\\begin{document}\\end{document}" : article(body);
            var report = TexPreflight.inspect("main.tex", Map.of("main.tex", source,
                    "part.tex", "", "part^^61.tex", ""), Set.of());
            assertEquals(List.of("main.tex"), report.inspected(), body);
            assertFalse(report.issues().isEmpty(), body);
            assertTrue(report.issues().stream().allMatch(i -> i.kind() == UNSUPPORTED), report::summary);
        }
    }

    @Test
    void balancesBracesInsideOptionsAndRescansUnresolvedTokens() {
        var balanced = article("\\includegraphics[alt={interval [0,1]},width=\\linewidth]{plot}");
        var report = TexPreflight.inspect("main.tex", Map.of("main.tex", balanced), Set.of("plot.png"));
        assertTrue(report.issues().isEmpty(), report::summary);
        var wrong = article("\\includegraphics[alt={text]{plot}");
        report = TexPreflight.inspect("main.tex", Map.of("main.tex", wrong), Set.of("plot.png"));
        assertTrue(report.issues().stream().anyMatch(i -> i.kind() == UNSUPPORTED));
        assertTrue(report.issues().stream().anyMatch(i -> i.kind() == STRUCTURE));
    }

    @Test
    void literalExamplesInsideProofsAreOpaqueAndFollowingChecksResume() {
        var report = TexPreflight.inspect(article("""
                \\begin{proof}
                \\begin{Verbatim*}
                \\begin{code}\\input{example}
                \\end{Verbatim*}
                \\begin{minted}{tex}
                \\label{example}\\begin{unfinished}
                \\end{minted}
                \\end{proof}
                \\ref{example}
                """));
        assertEquals(List.of(EXTERNAL_ACTION, UNKNOWN_LABEL), report.issues().stream().map(Issue::kind).toList());
        assertEquals(List.of(7, 11), report.issues().stream().map(Issue::line).toList());
    }

    @Test
    void codeEscapesAndLiteralBlocksInMacroArgumentsNeedManualReview() {
        for (String body : List.of(
                "\\begin{lstlisting}[escapechar=!]\n!\\label{a}!\n\\end{lstlisting}",
                "\\lstset{escapechar=!}\\begin{lstlisting}\n!\\label{a}!\n\\end{lstlisting}",
                "\\newcommand{\\sample}{\\verb|text|}",
                "\\newcommand{\\sample}{\\begin{verbatim}\ntext\n\\end{verbatim}}")) {
            assertTrue(TexPreflight.inspect(article(body)).issues().stream()
                    .anyMatch(i -> i.kind() == UNSUPPORTED), body);
        }
    }

    @Test
    void macroPlaceholdersDoNotEraseStaticPathProblemsOrPipeWarnings() {
        var report = TexPreflight.inspect(article("""
                \\includegraphics{../#1}
                \\input{#1}
                \\input{% continued
                  |#1}
                \\input "|\\name"
                """));
        assertEquals(List.of(INVALID_PATH, UNSUPPORTED, EXTERNAL_ACTION, EXTERNAL_ACTION),
                report.issues().stream().map(Issue::kind).toList());
        assertEquals(List.of(3, 4, 5, 7), report.issues().stream().map(Issue::line).toList());
    }

    @Test
    void normalCommentsAndSimpleListingsDoNotCreateAlerts() {
        var report = TexPreflight.inspect(article("""
                \\newcommand{\\pair}[1]{(#1,#1)}
                \\lstset{numbers=left}
                \\begin{lstlisting}[language=TeX]
                \\input{unused}
                \\end{lstlisting}
                \\label{x% ^^ not active
                  y}
                \\ref{xy}
                """));
        assertTrue(report.issues().isEmpty(), report::summary);
    }

    @Test
    void detectsUnbalancedStructureWithSourcePositions() {
        for (String bad : List.of("\\begin{proof}", "\\end{figure}", "\\section{Open", "}", "$open",
                "\\[x\\)", "\\verb!broken", "\\begin{verbatim}", "\\documentclass{book}")) {
            var report = TexPreflight.inspect(article(bad));
            assertTrue(report.issues().stream().anyMatch(i -> i.kind() == STRUCTURE && i.line() == 3), report::summary);
        }
        var fragment = TexPreflight.inspect("not a document");
        assertTrue(fragment.issues().stream().allMatch(i -> i.kind() == STRUCTURE));
        assertEquals(2, fragment.issues().size());
    }

    @Test
    void missingEndPointsToTheBeginningOfTheEnvironment() {
        var report = TexPreflight.inspect("\\documentclass{article}\n\n\\begin{document}\nBody.");
        assertEquals(1, report.issues().size());
        assertEquals(3, report.issues().getFirst().line());
    }

    @Test
    void overlongUnbracedFileNameDoesNotTriggerAResourceLookup() {
        var report = TexPreflight.inspect(article("\\input " + "./".repeat(50_000) + "section"));
        assertEquals(INVALID_PATH, report.issues().getFirst().kind());
        assertEquals(List.of("main.tex"), report.inspected());
    }

    @Test
    void checksTheEndOfLongManuscriptsAndReportsEveryFinding() {
        String text = "x".repeat(4 * 1024 * 1024 + 1);
        assertTrue(TexPreflight.inspect(article(text)).issues().isEmpty());
        var report = TexPreflight.inspect(article(text + "\n" + "\\write18\n".repeat(201) + "\\ref{missing}"));
        assertEquals(202, report.issues().size());
        assertEquals(EXTERNAL_ACTION, report.issues().getFirst().kind());
        assertEquals(UNKNOWN_LABEL, report.issues().getLast().kind());
    }

    @Test
    void checksLongLiteralReferenceListsAndDoesNotHideComputedArguments() {
        String text = "x".repeat(2048);
        var report = TexPreflight.inspect(article("\\label[" + text + "]{" + text + "}"
                + "\\cref{" + text + ",missing}\\label[" + text + "\\write18{unsafe}]{other}"));
        assertEquals(List.of(UNSUPPORTED, EXTERNAL_ACTION, UNKNOWN_LABEL),
                report.issues().stream().map(Issue::kind).toList(), report::summary);
    }

    @Test
    void distinctChaptersAndCrossReferencesDoNotCountAsRepeatedExpansion() {
        var files = new HashMap<String, String>();
        var body = new StringBuilder();
        for (int chapter = 0; chapter < 300; chapter++) {
            body.append("\\input{part").append(chapter).append("}\n");
            var section = new StringBuilder();
            for (int i = 0; i < 40; i++) {
                String name = chapter + "-" + i;
                section.append("\\label{").append(name).append("}\\ref{").append(name).append("}\n");
            }
            files.put("part" + chapter + ".tex", section.toString());
        }
        files.put("main.tex", article(body.toString()));
        var report = TexPreflight.inspect("main.tex", files, Set.of());
        assertTrue(report.issues().isEmpty(), report::summary);
        assertEquals(files.size(), report.inspected().size());
    }

    @Test
    void pathologicalNestingAndExponentialReinclusionStillReportIncompleteInspection() {
        assertEquals(LIMIT, TexPreflight.inspect("{".repeat(2000)).issues().getLast().kind());
        var files = new HashMap<String, String>();
        files.put("main.tex", article("\\input{part0}"));
        for (int i = 0; i < 20; i++) files.put("part" + i + ".tex", ("\\input{part" + (i + 1) + "}").repeat(2));
        files.put("part20.tex", "x");
        assertEquals(LIMIT, TexPreflight.inspect("main.tex", files, Set.of()).issues().getLast().kind());
    }

    @Test
    void handlesEscapedSpecialCharactersAndAdjacentInlineMath() {
        var source = article("""
                \\includegraphics[alt={\\{cost \\$1, 5\\% \\& \\#\\_\\}},width=\\linewidth]{plot}
                \\$10 and $x$$y$ and $a$$$b$$
                \\begin{align*}
                p &= \\{x \\mid x > 0\\} \\\\% \\end{align*}
                q &= 1 \\quad \\text{when $x$ is positive and \\$ is literal}
                \\end{align*}
                \\[\\begin{aligned}a &= b \\\\ c &= d\\end{aligned}\\]
                """);
        var report = TexPreflight.inspect("main.tex", Map.of("main.tex", source), Set.of("plot.pdf"));
        assertTrue(report.issues().isEmpty(), report::summary);
    }

    @Test
    void crossFileMathMismatchNamesBothLocationsWithoutEchoingManuscript() {
        var report = TexPreflight.inspect("paper/main.tex", Map.of(
                "paper/main.tex", article("\\input{start}\n\\input{finish}"),
                "paper/start.tex", "% ignored\r\n\\[ PRIVATE ",
                "paper/finish.tex", "\\% 10\r% \\]\r\n\\)"), Set.of());
        assertEquals(1, report.issues().size(), report::summary);
        var problem = report.issues().getFirst();
        assertEquals(STRUCTURE, problem.kind());
        assertEquals("paper/finish.tex", problem.file());
        assertEquals(3, problem.line());
        assertTrue(problem.message().contains("paper/start.tex 第 2 行"), report::summary);
        assertFalse(report.summary().contains("PRIVATE"));
    }

    @Test
    void detectsDisplayMathNestedInMathEnvironmentsButAllowsTextAndInnerAlignment() {
        for (String env : List.of("equation", "equation*", "math", "displaymath", "align", "alignat*",
                "flalign", "multline*", "gather", "eqnarray*")) {
            for (String nested : List.of("$a$", "\\[a\\]", "\\begin{equation}a\\end{equation}")) {
                var report = TexPreflight.inspect(article("\\begin{" + env + "}\n" + nested + "\n\\end{" + env + "}"));
                assertEquals(1, report.issues().size(), report::summary);
                Issue issue = report.issues().getFirst();
                assertEquals(STRUCTURE, issue.kind());
                assertEquals(4, issue.line());
                assertTrue(issue.message().contains("main.tex 第 3 行"), report::summary);
            }
        }
    }

    @Test
    void unmatchedScalableDelimitersCannotCrossMathGroupsOrSeparateEquations() {
        var report = TexPreflight.inspect(article("""
                $\\left( PRIVATE$
                $x\\right)$
                \\[\\frac{\\left( x}{y \\right)}\\]
                \\begin{equation}
                x \\middle| y
                \\end{equation}
                """));
        assertEquals(List.of(3, 4, 5, 5, 7), report.issues().stream().map(Issue::line).toList(), report::summary);
        assertTrue(report.issues().stream().allMatch(i -> i.kind() == STRUCTURE));
        assertFalse(report.summary().contains("PRIVATE"));
        var valid = TexPreflight.inspect("main.tex", Map.of(
                "main.tex", article("\\[\\left\\{ x\\middle| \\input{interval} \\right.\\]\n"
                        + "% \\left(\n\\verb|$\\right)$|\n$\\left( \\text{for $y$} \\right)$"),
                "interval.tex", "x \\in \\left(0,1\\right]"), Set.of());
        assertTrue(valid.issues().isEmpty(), valid::summary);
    }

    @Test
    void mathCannotSpanClosingGroupOrEnvironmentAndScannerRecovers() {
        for (String body : List.of("{\\( x } \\)", "\\begin{proof}\\[x\\end{proof}\\]",
                "\\begin{equation}{x\\end{equation}}")) {
            var report = TexPreflight.inspect(article(body + "\n\\write18{PRIVATE}"));
            assertTrue(report.issues().stream().anyMatch(i -> i.kind() == STRUCTURE && i.line() == 3), report::summary);
            assertEquals(EXTERNAL_ACTION, report.issues().getLast().kind());
            assertEquals(4, report.issues().getLast().line());
            assertFalse(report.summary().contains("PRIVATE"));
        }
    }
}
