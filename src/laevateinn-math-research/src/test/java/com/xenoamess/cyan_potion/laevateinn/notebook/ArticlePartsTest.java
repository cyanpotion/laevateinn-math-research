package com.xenoamess.cyan_potion.laevateinn.notebook;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ArticlePartsTest {
    @Test void nestedAndRepeatedChaptersProduceAStandaloneReversibleEdition() throws Exception {
        var files = Map.of("main.tex", "# Introduction\r\n\\input{./sections/results}\r\n\\include{end.tex}",
                "sections/results.tex", "\\section*{Results}\n\\input{lemma}\n\\input{lemma}\n",
                "lemma.tex", "\\subsection{Lemma}\nFor $x=1$, we have $x^2=1$.",
                "end.tex", "\\subsubsection{Proof}\nBy substitution.");
        var body = ArticleParts.assemble(files.get("main.tex"), files::get);
        assertEquals("# Introduction\r\n# Results\n" + "## Lemma\nFor $x=1$, we have $x^2=1$.\n".repeat(2)
                + "### Proof\nBy substitution.", body);
        var source = ArticleSource.write("A lemma", body);
        assertFalse(source.contains("\\input"));
        assertEquals(body, ArticleSource.read(source).orElseThrow().body());
        assertEquals(source, ArticleSource.regenerate("A lemma", body, source));
    }

    @Test void preventsTraversalCyclesAndTornSnapshots() {
        for (String path : List.of("../private", "/tmp/private", "C:/folder", "a\\b", "a//b", ".git/secret", "main")) {
            assertThrows(IOException.class, () -> ArticleParts.assemble("\\input{" + path + "}",
                    name -> fail("Untrusted path was opened")));
        }
        assertThrows(IOException.class, () -> ArticleParts.assemble("\\input{a}", name -> "\\include{a}"));
        var calls = new AtomicInteger();
        assertThrows(IOException.class, () -> ArticleParts.assemble("\\input{a}", name -> name.equals("main.tex")
                ? "\\input{a}" : "Body " + calls.incrementAndGet()));
        assertEquals(2, calls.get());
    }
}
