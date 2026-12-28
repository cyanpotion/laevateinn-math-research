package com.xenoamess.cyan_potion.laevateinn.orchestration;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OutboundMaterialTest {
    private final ResearchInstructions instructions = new ResearchInstructions(
            new RuleLoader(Path.of("math_research_public")));

    @Test
    void aLongPublicWordDoesNotMaskAnEmailAddressAtItsEnd() throws IOException {
        String word = "a".repeat(100_000);
        for (boolean blind : List.of(true, false)) {
            OutboundMaterial.check(word, blind);
            for (String address : List.of(word + "@example.org", word + ".notes+tag＠example.org")) {
                var error = assertThrows(IOException.class, () -> OutboundMaterial.check(address, blind));
                assertFalse(error.getMessage().contains("example.org"));
            }
        }
    }

    @Test
    void aBlankTexAuthorDoesNotHideAnIdentifyingFirstParagraph() throws Exception {
        for (String line : List.of("Author: Ada Example", "Authors: Ada Example and Jules Fiction",
                "**Author:** Ada Example", "作者：示例甲", "作者姓名 = 示例甲", "通讯作者：示例甲",
                "By Ada Example", "by A. Example", "By Éva O’Example", "BY ADA EXAMPLE",
                "By Ada Example and Jules Fiction", "By 示例甲", "## Ｂｙ Ada Example",
                "作者 示例甲", "Prepared by A.B. Example", "Author: Anonymous Example")) {
            String tex = ArticleSource.write("Synthetic theorem", line + "\n\nTheorem 1. One equals one.");
            var draft = ArticleSource.read(tex).orElseThrow();
            String frozen = draft.title() + "\n" + draft.body();
            for (boolean blind : List.of(true, false)) {
                var rejected = assertThrows(IOException.class, () -> OutboundMaterial.check(frozen, blind), line);
                assertFalse(rejected.getMessage().contains(line));
            }
        }
    }

    @Test
    void blockedBeforePreparingEitherRoleEvenWhenTheContextIncludesEarlierReferences() throws Exception {
        String body = "Title\nBy Ada Example\n\nA result.";
        String context = "# References\n[1] A. Example, On Paths, 2025.\n当前可编辑稿件\n";
        for (int step : List.of(3, 5, 6)) {
            var paper = new ResearchInstructions.Paper("p", "v1", "Title", "Question",
                    step == 3 ? context + body : "Context", step == 3 ? "" : body);
            assertThrows(IOException.class, () -> instructions.prepare(ResearchRun.start("p", step), paper));
        }
    }

    @Test
    void signedDocumentsStayOutOfCoordinatorContextAndInterjections() {
        for (String signed : List.of("Title\r\nBy Ada Example", "作者: 示例甲", "Authors: Ada Example",
                "Title\n\\author{Ada Example}", "\\textbackslash{}author\\{Ada Example\\}",
                "\\hypersetup{pdfauthor={Ada Example}}")) {
            assertThrows(IOException.class, () -> OutboundMaterial.check(signed, false), signed);
        }
        assertThrows(IOException.class, () -> OutboundMaterial.check("## Ｂｙ\u200B Ada Example", true));
    }

    @Test
    void mathAndReferenceAuthorsSurviveBothChecksVerbatim() throws Exception {
        String text = """
                Title
                Author: Anonymous
                作者：匿名
                By induction, this holds for all n.
                By Euler's formula, the result follows.
                By Euler’s Theorem
                By Mathematical Induction
                By Theorem 1, only two cases remain.
                By Cauchy-Schwarz inequality, the estimate holds.
                # References
                [1] A. Example, On Paths, 2025.
                Author: A. Example
                作者：示例甲
                @article{ref,
                  author = {Ada Example},
                  title = {By Induction}}
                """;
        var paper = new ResearchInstructions.Paper("p", "v1", "Title", "Question", "Context", text);
        assertEquals(text, instructions.prepare(ResearchRun.start("p", 6), paper).independent().orElseThrow().input());
        assertThrows(IOException.class, () -> OutboundMaterial.check(text + "\n# Appendix\nBy Ada Example", true));
        assertThrows(IOException.class, () -> OutboundMaterial.check(text + "\n\\author{Ada Example}", true));
        OutboundMaterial.check("\\author{Anonymous}\n@article{x,\nauthor = {Ada Example}\n}", false);
    }
}
