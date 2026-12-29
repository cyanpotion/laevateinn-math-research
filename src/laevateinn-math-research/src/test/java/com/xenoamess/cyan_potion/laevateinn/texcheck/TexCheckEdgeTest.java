package com.xenoamess.cyan_potion.laevateinn.texcheck;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight.Issue;
import com.xenoamess.cyan_potion.laevateinn.texdesk.TexDesk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class TexCheckEdgeTest {
    private static String article(String body) {
        return "\\documentclass{article}\r\n\\begin{document}\r\n" + body + "\r\n\\end{document}\r\n";
    }

    @Test
    void innerMathEnvironmentsNeedAnOuterFormulaButNotAnExtraFormulaInAnEquation() {
        for (String env : List.of("aligned", "alignedat", "gathered", "split", "cases", "pmatrix", "array")) {
            String row = switch (env) {
                case "alignedat" -> "{1}x &= 1";
                case "array" -> "{c}x";
                case "split" -> "x &= 1";
                default -> "x";
            };
            String inner = "\\begin{" + env + "}" + row + "\\end{" + env + "}";
            var outside = TexPreflight.inspect(article(inner + "\n\\ref{Private}"));
            assertEquals(List.of(STRUCTURE, UNKNOWN_LABEL), outside.issues().stream().map(Issue::kind).toList(),
                    outside::summary);
            assertEquals(List.of(3, 4), outside.issues().stream().map(Issue::line).toList());
            assertFalse(outside.summary().contains("Private"));
            var inside = TexPreflight.inspect(article("\\begin{equation}" + inner + "\\end{equation}"));
            assertTrue(inside.issues().isEmpty(), inside::summary);
        }
    }

    @Test
    void typedLabelsAndStarredReferencesResolveAcrossFilesAndKeepRealDuplicateLocations() {
        var files = Map.of("稿件/main.tex", article("""
                \\Cref% continued
                  *{eq:one,eq:two}
                \\input{分章/Proof}
                \\label{eq:one}
                \\autopageref{Private}
                """), "稿件/分章/Proof.tex", """
                \\begin{align}
                x &= 1 \\label[equation]{eq:one} \\\\
                y &= 2 \\label% explicit type
                [equation]{eq:two}
                \\end{align}
                """);
        var report = TexPreflight.inspect("稿件/main.tex", files, Set.of());
        assertEquals(List.of(DUPLICATE_LABEL, UNKNOWN_LABEL), report.issues().stream().map(Issue::kind).toList(),
                report::summary);
        assertEquals(List.of(6, 7), report.issues().stream().map(Issue::line).toList());
        assertTrue(report.issues().getFirst().message().contains("稿件/分章/Proof.tex 第 2 行"));
        assertFalse(report.summary().contains("Private"));
    }

    @Test
    void dynamicLabelTypeDoesNotHideNestedCommandsOrDefineALabel() {
        var report = TexPreflight.inspect(article("\\label[\\write18{Private}]{eq:x}\n\\ref{eq:x}"));
        assertEquals(List.of(UNSUPPORTED, EXTERNAL_ACTION, UNKNOWN_LABEL),
                report.issues().stream().map(Issue::kind).toList(), report::summary);
        assertFalse(report.summary().contains("Private"));
    }

    @Test
    void verbatimAtSignsDoNotInventLabelsOrCommentOutFollowingReferences() {
        var report = TexPreflight.inspect(article("""
                \\verb@\\label{example} % $@ \\ref{example}
                \\verb@\\write18{private}@ \\ref{known}
                \\label{known}
                """));
        assertEquals(List.of(UNKNOWN_LABEL), report.issues().stream().map(Issue::kind).toList(), report::summary);
        assertEquals(3, report.issues().getFirst().line());

        var internal = TexPreflight.inspect(article("""
                \\makeatletter
                \\verb@macro\\write18{private}@
                \\makeatother
                \\verb@\\write18{example}@
                """));
        assertEquals(List.of(EXTERNAL_ACTION), internal.issues().stream().map(Issue::kind).toList(), internal::summary);
        assertEquals(4, internal.issues().getFirst().line());
    }

    @Test
    void englishHintFollowsAllFindingsAndDoesNotChangeOrdinaryPreflight() {
        String draft = article("An example.\r\uD840\uDC00");
        assertTrue(TexPreflight.inspect(draft).issues().isEmpty());
        assertEquals(4, TexPreflight.inspectEnglish(draft).issues().getFirst().line());
        var full = TexPreflight.inspectEnglish(article("示例\n" + "\\input{missing}\n".repeat(200)));
        assertEquals(201, full.issues().size());
        assertTrue(full.issues().subList(0, 200).stream().allMatch(i -> i.kind() == MISSING_FILE));
        assertEquals(UNSUPPORTED, full.issues().getLast().kind());
    }

    @Test
    void manualEnglishCheckLocatesProseOnlyAndKeepsTheSourceEditable(@TempDir Path home) throws IOException {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Bound", "How large?").id(), "").id();
        book.saveDraft(id, "Bound", "Upper bound.");
        String body = """
                % 中文说明
                See \\ref{图一} and \\cite{来源}. \\label{图一}
                \\includegraphics{图表/plot.pdf}
                \\verb|示例| and $x \\in X$.
                \\begin{thebibliography}{9}\\bibitem{来源} 原题。\\end{thebibliography}
                """;
        String first = TexDesk.template(book, id, 1, home, profile).lines().findFirst().orElseThrow();
        String saved = TexDesk.save(book, id, 1, home, profile, first + "\n" + article(body));
        assertTrue(saved.contains("本地 Git"), saved);
        assertFalse(saved.contains("汉字"), saved);
        String next = TexDesk.template(book, id, 1, home, profile).lines().findFirst().orElseThrow();
        String revised = article(body + "At 50\\% confidence, 合成正文。");
        String receipt = TexDesk.save(book, id, 1, home, profile, next + "\n" + revised);
        assertTrue(receipt.contains("本地 Git"), receipt);
        for (String report : List.of(receipt, TexDesk.report(book, id, 1, home, profile))) {
            assertTrue(report.contains("第 8 行") && report.contains("汉字"), report);
            assertFalse(report.contains("合成正文"));
        }
        assertTrue(TexDesk.template(book, id, 1, home, profile).endsWith(revised));
    }
}
