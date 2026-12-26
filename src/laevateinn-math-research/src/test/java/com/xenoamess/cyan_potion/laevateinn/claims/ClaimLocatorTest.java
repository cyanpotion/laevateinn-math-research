package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimLocator.Candidate;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClaimLocatorTest {
    @Test void keepsOneBasedMixedEndingLineNumbersAndDuplicateHeadings() {
        String body = "\r\nTheorem 2.1. A bound.\rProof.\n  Claim: A.\n\nClaim: A.";
        assertEquals(List.of(new Candidate(2, "Theorem 2.1. A bound."),
                new Candidate(4, "Claim: A."), new Candidate(6, "Claim: A.")), ClaimLocator.find(body));
    }

    @Test void recognizesHeadingsAndStarredEnvironmentsButNotCrossReferences() {
        String body = """
                # Main Theorem (Trees)
                Theorem 3.2 implies the assertion.
                ## **PROPOSITION 3.** Another form
                __Corollary A.2__
                Theorematic language
                \\begin{lemma*}[A fact]\\label{lem:fact}
                \\textbf{Claim 2:} Two cases
                \\paragraph{Counterexample.}
                \\begin{thm} X. \\end{thm} \\begin{thm} Y.
                Construction:
                Proof of Lemma 1.
                Theorem 1 is a special case.
                """;
        assertEquals(List.of(1, 3, 4, 6, 7, 8, 9, 10),
                ClaimLocator.find(body).stream().map(Candidate::line).toList());
    }

    @Test void ignoresCommentedAndLiteralExamplesWithoutRunningTex() {
        String body = """
                % \\begin{theorem}
                ````tex
                ```
                Theorem 1.
                ````
                ~~~
                Lemma 1.
                ~~~~
                \\begin{minted}{tex}
                \\begin{prop}
                \\end{minted}
                \\begin{comment}ignored\\end{comment}
                \\newtheorem{lemma}{Lemma}
                \\input{extra}
                Lemma.
                """;
        assertEquals(List.of(new Candidate(15, "Lemma.")), ClaimLocator.find(body));
        assertTrue(ClaimLocator.find("").isEmpty());
    }

    @Test void fileExamplesCannotAddClaimsOrDeclareNewTheoremKindsInTheMainText() {
        for (String environment : List.of("filecontents", "filecontents*", "VerbatimOut", "SaveVerbatim",
                "BVerbatim", "LVerbatim")) {
            String body = """
                    \\newtheorem{actual}{Lemma}
                    \\begin{%s}{example.tex}
                    \\newtheorem{sample}{Lemma}
                    \\begin{theorem}Only an example.\\end{theorem}
                    Theorem. Another example.
                    \\end{%s}
                    \\begin{sample}
                    \\begin{actual}
                    \\begin{theorem}Real claim.\\end{theorem}
                    """.formatted(environment, environment);
            assertEquals(List.of(8, 9), ClaimLocator.find(body).stream().map(Candidate::line).toList(), environment);
        }
        assertTrue(ClaimLocator.find("\\begin{filecontents*}{sample.tex}\nClaim. An incomplete file.").isEmpty());
    }

    @Test void preparesSafeSingleFieldHintsFromNumberedSectionTitles() {
        String body = """
                ## 1.3. Main Theorem for trees
                <!--
                Claim: hidden
                -->
                \\subsection*{Lemma on graphs}
                ## Lemmas in use
                """ + "Claim:\ta｜b\u202E𝑘\u2028c";
        assertEquals(List.of(new Candidate(1, "## 1.3. Main Theorem for trees"),
                new Candidate(5, "\\subsection*{Lemma on graphs}"),
                new Candidate(7, "Claim: a|b 𝑘 c")), ClaimLocator.find(body));
    }

    @Test void tracksCustomTheoremCaptionsOnlyAfterTheirActualDeclarations() {
        String body = """
                \\begin{estimate}
                % \\newtheorem{note}{Claim}
                \\newtheorem{estimate}[thm]{Lemma}
                \\newtheorem*{check}{Computer-assisted Result}
                \\newtheorem{note}{Remark}
                \\begin{estimate}[Small case]
                \\begin{check}
                \\begin{note}
                \\begin{verbatim}
                \\newtheorem{demo}{Theorem}
                \\end{verbatim}
                \\begin{demo}
                Computer-assisted result. The finite cases agree.
                ## Computational result
                """;
        assertEquals(List.of(6, 7, 13, 14), ClaimLocator.find(body).stream().map(Candidate::line).toList());
        assertTrue(ClaimLocator.find("\\begin{estimate}").isEmpty());
    }

    @Test void capsLongLinesWithoutSplittingSupplementaryCharacters() {
        String text = "Fact: " + "𝑘".repeat(4096);
        var heading = ClaimLocator.find(text).getFirst().heading();
        assertEquals("Fact: " + "𝑘".repeat(173) + "…", heading);
        assertTrue(ClaimLocator.find("Theorem 1" + ".1".repeat(30_000) + " implies this.").isEmpty());
    }
}
