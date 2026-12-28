package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class OpeningFormulaFormatTest {
    @Test void openingGivesTheWholeRendererVocabularyOnceInACompactBlock() throws IOException {
        String syntax = ArticleSource.formulaSyntax();
        String instruction = StageReply.instruction(new OpeningStage().format(false));
        assertTrue(instruction.contains(syntax));
        assertEquals(instruction.indexOf(syntax), instruction.lastIndexOf(syntax));
        assertTrue(syntax.getBytes(UTF_8).length <= 2048);
        var commands = syntax.lines().filter(line -> line.matches("[A-Za-z ]+"))
                .flatMap(line -> Arrays.stream(line.split(" "))).toList();
        assertEquals(266, commands.size());
        assertEquals(commands.size(), commands.stream().distinct().count());
        assertTrue(commands.containsAll(List.of("frac", "operatorname", "mathbb", "alpha", "Gamma", "left", "right")));
        // Check the renderer's lexical gate, not whether an isolated command has all its TeX arguments.
        for (String command : commands) {
            String source = ArticleSource.write("Test", "$\\" + command + "{}$");
            assertTrue(source.contains("\\" + command + "{}"), command);
        }
    }

    @Test void exampleSurvivesJsonDecodingAndTheArticlePreflight() throws IOException {
        String prompt = new OpeningStage().format(false);
        String formula = "$\\frac{1}{n}$";
        String json = new JsonMapper().writeValueAsString(formula);
        assertTrue(prompt.contains(json));
        var reply = StageReply.parse("""
                {"status":"INCOMPLETE","summary":"仍需论证。","quote":"仍需论证。","gaps":["证明"],"data":{"body":%s}}
                """.formatted(json));
        String body = reply.data().path("body").textValue();
        assertEquals(formula, body);
        String source = ArticleSource.write("Reciprocals", body);
        assertTrue(TexPreflight.inspect(source).issues().isEmpty());
        assertEquals(formula, ArticleSource.read(source).orElseThrow().body());
    }

    @Test void syntaxGuidanceDoesNotPermitEnvironmentsNewCommandsOrUnsafeFormulaText() throws IOException {
        String prompt = new OpeningStage().format(false);
        assertTrue(prompt.contains("$...$") && prompt.contains("$$...$$"));
        assertTrue(prompt.contains("花括号须配对") && prompt.contains("^^") && prompt.contains("$%#&@"));
        assertFalse(prompt.contains("64 层"));
        String escapes = "{}|,;:! %&#_$";
        assertTrue(prompt.contains(escapes));
        for (char c : escapes.toCharArray()) ArticleSource.write("Test", "$x\\" + c + "y$");
        ArticleSource.write("Test", "$" + "{".repeat(65) + "x" + "}".repeat(65) + "$");
        for (String invalid : List.of("$" + "{".repeat(65) + "x" + "}".repeat(64) + "$",
                "$x\ny$", "# $$x$$", "$x^\\boxed{2}$", "$\\Frac{1}{2}$", "$\\begin{cases}x\\end{cases}$",
                "$\\input{file}$", "$\\def\\x{1}$", "$x%$", "$x#$", "$x&y$", "$x@$", "$x^^y$")) {
            assertThrows(IOException.class, () -> ArticleSource.write("Test", invalid), invalid);
        }
        assertThrows(IOException.class, () -> ArticleSource.write("$$x$$", "Text."));
    }

    @Test void renderingFailuresUseOnlyRecognizedLocalAdvice() {
        var special = assertThrows(ArticleSource.LineError.class, () -> ArticleSource.write("Test", "$x^^y$"));
        assertTrue(OpeningStage.failureAdvice(special.getMessage()).contains("稿件格式"));
        String memory = "本机可用内存不足，无法完整处理排版源码。请释放内存后重试。";
        assertTrue(OpeningStage.failureAdvice(memory).contains("释放内存"));
        assertTrue(OpeningStage.failureAdvice(memory + " private").isEmpty());
    }
}
